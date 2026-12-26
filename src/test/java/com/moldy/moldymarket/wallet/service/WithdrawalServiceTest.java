package com.moldy.moldymarket.wallet.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.adminaudit.AdminAuditService;
import com.moldy.moldymarket.wallet.dto.response.TransferEvidenceResponse;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mapstruct.factory.Mappers;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.wallet.config.WithdrawalAutoApprovalProperties;
import com.moldy.moldymarket.wallet.dto.request.CompleteWithdrawalRequest;
import com.moldy.moldymarket.wallet.dto.request.WithdrawalRequest;
import com.moldy.moldymarket.wallet.dto.response.WithdrawalResponse;
import com.moldy.moldymarket.wallet.entity.Wallet;
import com.moldy.moldymarket.wallet.entity.Withdrawal;
import com.moldy.moldymarket.wallet.entity.TransferClaim;
import com.moldy.moldymarket.wallet.enums.EvidenceKind;
import com.moldy.moldymarket.wallet.enums.WithdrawalStatus;
import com.moldy.moldymarket.wallet.mapper.WithdrawalMapper;
import com.moldy.moldymarket.wallet.payout.PayoutService;
import com.moldy.moldymarket.wallet.repository.EscrowHoldRepository;
import com.moldy.moldymarket.wallet.repository.WalletRepository;
import com.moldy.moldymarket.wallet.repository.WalletTransactionRepository;
import com.moldy.moldymarket.wallet.repository.WithdrawalRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WithdrawalServiceTest {

    @Mock WalletRepository walletRepository;
    @Mock WithdrawalRepository withdrawalRepository;
    @Mock WalletTransactionRepository walletTransactionRepository;
    @Mock EscrowHoldRepository escrowHoldRepository;
    @Mock WithdrawalMapper withdrawalMapper;
    @Mock WithdrawalAutoApprovalProperties autoApprovalProperties;
    @Mock PayoutService payoutService;
    @Mock ApplicationEventPublisher events;
    @Mock TransferEvidenceService transferEvidenceService;
    @Mock CurrentUser currentUser;
    @Mock AdminAuditService audit;

    @InjectMocks WithdrawalService withdrawalService;

    UUID userId = UUID.randomUUID();
    User user;
    Wallet wallet;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setId(userId);
        wallet = new Wallet();
        wallet.setId(5L);
        wallet.setUserId(userId);
        wallet.setAvailableBalance(BigDecimal.valueOf(500000));
        wallet.setPendingWithdrawBalance(BigDecimal.ZERO);
    }

    @ParameterizedTest
    @EnumSource(WithdrawalStatus.class)
    void adminDetailLimitsAccountAndEvidenceToTheirRespectiveStates(WithdrawalStatus status) {
        var withdrawal = new Withdrawal();
        withdrawal.setId(42L);
        withdrawal.setStatus(status);
        withdrawal.setBankAccountNumber("0123456789");
        when(withdrawalRepository.findByIdForUpdate(42L)).thenReturn(Optional.of(withdrawal));
        when(withdrawalMapper.toWithdrawalResponse(withdrawal))
                .thenReturn(Mappers.getMapper(WithdrawalMapper.class).toWithdrawalResponse(withdrawal));
        var evidence = mock(TransferEvidenceResponse.class);
        if (status == WithdrawalStatus.COMPLETED) {
            when(transferEvidenceService.findForAdmin(TransferEvidenceService.REF_WITHDRAWAL, "42"))
                    .thenReturn(Optional.of(evidence));
        }
        if (status == WithdrawalStatus.PROCESSING) {
            when(currentUser.findCurrentUser()).thenReturn(user);
            withdrawalService.claimTransfer(42L);
        }
        var result = withdrawalService.getAdminDetail(42L);
        assertThat(result.withdrawal().maskedBankAccountNumber()).isEqualTo("****6789");
        assertThat(result.toString()).doesNotContain("0123456789");
        if (status == WithdrawalStatus.PROCESSING) {
            assertThat(result.bankAccountNumber()).isEqualTo("0123456789");
            verify(audit).recordWithdrawalAccountView(42L, status);
        } else {
            assertThat(result.bankAccountNumber()).isNull();
            verifyNoInteractions(audit);
        }
        if (status == WithdrawalStatus.COMPLETED) {
            assertThat(result.evidence()).isSameAs(evidence);
        } else {
            assertThat(result.evidence()).isNull();
            verifyNoInteractions(transferEvidenceService);
        }
    }

    @Test
    void rejectsWithdrawalForAnotherUsersWallet() {
        when(currentUser.findCurrentUser()).thenReturn(user);
        var request = new WithdrawalRequest(
                UUID.randomUUID(), BigDecimal.valueOf(100000),
                "VCB", "0123456789", "NGUYEN VAN A", "idem-1"
        );

        assertThatThrownBy(() -> withdrawalService.requestWithdrawal(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);
        verifyNoInteractions(walletRepository, withdrawalRepository);
    }

    @Test
    void insufficientFundsDoNotMoveBalanceOrRecordAWithdrawal() {
        when(currentUser.findCurrentUser()).thenReturn(user);
        when(walletRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(wallet));
        var request = new WithdrawalRequest(
                userId, BigDecimal.valueOf(500001), "VCB", "0123456789", "TEST ACCOUNT", "idem-funds"
        );

        assertThatThrownBy(() -> withdrawalService.requestWithdrawal(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INSUFFICIENT_BALANCE);
        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("500000");
        assertThat(wallet.getPendingWithdrawBalance()).isEqualByComparingTo("0");
        verify(withdrawalRepository, never()).save(any());
        verifyNoInteractions(walletTransactionRepository, payoutService, events);
    }

    @Test
    void retryingAnExistingWithdrawalDoesNotHoldTheBalanceTwice() {
        var existing = new Withdrawal();
        existing.setId(99L);
        existing.setWalletId(wallet.getId());
        existing.setAmount(BigDecimal.valueOf(100000));
        existing.setStatus(WithdrawalStatus.REQUESTED);
        when(currentUser.findCurrentUser()).thenReturn(user);
        when(walletRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(wallet));
        when(withdrawalRepository.findByWalletIdAndIdempotencyKey(wallet.getId(), "idem-retry")).thenReturn(Optional.of(existing));
        var response = mock(WithdrawalResponse.class);
        when(withdrawalMapper.toWithdrawalResponse(existing)).thenReturn(response);
        var request = new WithdrawalRequest(
                userId, existing.getAmount(), "VCB", "0123456789", "TEST ACCOUNT", "idem-retry"
        );

        assertThat(withdrawalService.requestWithdrawal(request)).isSameAs(response);
        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("500000");
        assertThat(wallet.getPendingWithdrawBalance()).isEqualByComparingTo("0");
        verify(walletRepository).findByUserIdForUpdate(userId);
        verify(withdrawalRepository, never()).save(any());
        verifyNoInteractions(walletTransactionRepository, payoutService, events);
    }

    @Test
    void ownerCanCancelRequestedWithdrawalAndRestoreAvailableBalance() {
        wallet.setAvailableBalance(BigDecimal.valueOf(300000));
        wallet.setPendingWithdrawBalance(BigDecimal.valueOf(200000));
        Withdrawal withdrawal = new Withdrawal();
        withdrawal.setId(99L);
        withdrawal.setWalletId(wallet.getId());
        withdrawal.setAmount(BigDecimal.valueOf(200000));
        withdrawal.setStatus(WithdrawalStatus.REQUESTED);

        when(currentUser.findCurrentUser()).thenReturn(user);
        when(walletRepository.findByUserId(userId)).thenReturn(Optional.of(wallet));
        when(withdrawalRepository.findByIdForUpdate(99L)).thenReturn(Optional.of(withdrawal));
        when(walletRepository.findByIdForUpdate(wallet.getId())).thenReturn(Optional.of(wallet));
        when(withdrawalRepository.save(withdrawal)).thenReturn(withdrawal);
        when(withdrawalMapper.toWithdrawalResponse(withdrawal)).thenReturn(mock(WithdrawalResponse.class));

        withdrawalService.cancelMyWithdrawal(99L);

        assertThat(withdrawal.getStatus()).isEqualTo(WithdrawalStatus.CANCELLED);
        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo(BigDecimal.valueOf(500000));
        assertThat(wallet.getPendingWithdrawBalance()).isEqualByComparingTo(BigDecimal.ZERO);
        verify(walletTransactionRepository).save(any());
    }

    @Test
    void cannotCancelAnotherUsersWithdrawal() {
        Withdrawal otherWithdrawal = new Withdrawal();
        otherWithdrawal.setId(100L);
        otherWithdrawal.setWalletId(999L);
        otherWithdrawal.setStatus(WithdrawalStatus.REQUESTED);

        when(currentUser.findCurrentUser()).thenReturn(user);
        when(walletRepository.findByUserId(userId)).thenReturn(Optional.of(wallet));
        when(withdrawalRepository.findByIdForUpdate(100L)).thenReturn(Optional.of(otherWithdrawal));

        assertThatThrownBy(() -> withdrawalService.cancelMyWithdrawal(100L))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);
    }

    @Test
    void adminCanCompleteWithdrawalWithValidEvidence() {
        Withdrawal withdrawal = createProcessingWithdrawal();
        UUID evidenceId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();

        wallet.setPendingWithdrawBalance(BigDecimal.valueOf(200000));

        CompleteWithdrawalRequest request = new CompleteWithdrawalRequest(
                List.of(evidenceId),
                "Bank transfer reference: ABC123"
        );

        when(withdrawalRepository.findByIdForUpdate(99L))
                .thenReturn(Optional.of(withdrawal));
        when(currentUser.findCurrentUser()).thenReturn(user);
        when(walletRepository.findByIdForUpdate(wallet.getId()))
                .thenReturn(Optional.of(wallet));

        user.setId(adminId);
        withdrawal.setTransferClaim(null);
        withdrawalService.claimTransfer(99L);

        when(withdrawalMapper.toWithdrawalResponse(withdrawal))
                .thenReturn(mock(WithdrawalResponse.class));

        WithdrawalResponse response = withdrawalService.complete(99L, request);

        assertThat(withdrawal.getStatus())
                .isEqualTo(WithdrawalStatus.COMPLETED);

        assertThat(withdrawal.getProcessedAt()).isNotNull();

        assertThat(wallet.getPendingWithdrawBalance())
                .isEqualByComparingTo(BigDecimal.ZERO);

        verify(transferEvidenceService).attach(
                EvidenceKind.WITHDRAWAL,
                TransferEvidenceService.REF_WITHDRAWAL,
                "99",
                List.of(evidenceId),
                "Bank transfer reference: ABC123",
                adminId
        );

        verify(withdrawalRepository).save(withdrawal);
        verify(walletRepository).save(wallet);
        verify(walletTransactionRepository).save(any());

        assertThat(response).isNotNull();
    }

    @Test
    void adminCannotCompleteWithdrawalWithoutEvidence() {
        Withdrawal withdrawal = createProcessingWithdrawal();

        CompleteWithdrawalRequest request = new CompleteWithdrawalRequest(
                List.of(),
                "No evidence"
        );

        when(withdrawalRepository.findByIdForUpdate(99L))
                .thenReturn(Optional.of(withdrawal));
        when(currentUser.findCurrentUser()).thenReturn(user);

        doThrow(new AppException(ErrorCode.INVALID_REQUEST))
                .when(transferEvidenceService)
                .attach(
                        EvidenceKind.WITHDRAWAL,
                        TransferEvidenceService.REF_WITHDRAWAL,
                        "99",
                        List.of(),
                        "No evidence",
                        userId
                );

        assertThatThrownBy(() ->
                withdrawalService.complete(99L, request)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_REQUEST
                );

        assertThat(withdrawal.getStatus())
                .isEqualTo(WithdrawalStatus.PROCESSING);

        verify(withdrawalRepository, never()).save(any());
        verify(walletRepository, never()).save(any());
        verify(walletTransactionRepository, never()).save(any());
    }

    @Test
    void adminCannotCompleteWithdrawalWithMoreThanFiveEvidenceFiles() {
        Withdrawal withdrawal = createProcessingWithdrawal();

        List<UUID> evidenceIds = List.of(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID()
        );

        CompleteWithdrawalRequest request = new CompleteWithdrawalRequest(
                evidenceIds,
                "Too many files"
        );

        when(withdrawalRepository.findByIdForUpdate(99L))
                .thenReturn(Optional.of(withdrawal));
        when(currentUser.findCurrentUser()).thenReturn(user);

        doThrow(new AppException(ErrorCode.INVALID_REQUEST))
                .when(transferEvidenceService)
                .attach(
                        EvidenceKind.WITHDRAWAL,
                        TransferEvidenceService.REF_WITHDRAWAL,
                        "99",
                        evidenceIds,
                        "Too many files",
                        userId
                );

        assertThatThrownBy(() ->
                withdrawalService.complete(99L, request)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_REQUEST
                );

        assertThat(withdrawal.getStatus())
                .isEqualTo(WithdrawalStatus.PROCESSING);

        verify(withdrawalRepository, never()).save(any());
        verify(walletRepository, never()).save(any());
    }

    @Test
    void adminCannotCompleteWithdrawalWhenEvidenceFileValidationFails() {
        Withdrawal withdrawal = createProcessingWithdrawal();

        UUID evidenceId = UUID.randomUUID();

        CompleteWithdrawalRequest request = new CompleteWithdrawalRequest(
                List.of(evidenceId),
                "Invalid file purpose"
        );

        when(withdrawalRepository.findByIdForUpdate(99L))
                .thenReturn(Optional.of(withdrawal));
        when(currentUser.findCurrentUser()).thenReturn(user);

        doThrow(new AppException(ErrorCode.INVALID_REQUEST))
                .when(transferEvidenceService)
                .attach(
                        EvidenceKind.WITHDRAWAL,
                        TransferEvidenceService.REF_WITHDRAWAL,
                        "99",
                        List.of(evidenceId),
                        "Invalid file purpose",
                        userId
                );

        assertThatThrownBy(() ->
                withdrawalService.complete(99L, request)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_REQUEST
                );

        assertThat(withdrawal.getStatus())
                .isEqualTo(WithdrawalStatus.PROCESSING);

        verify(withdrawalRepository, never()).save(any());
        verify(walletRepository, never()).save(any());
        verify(walletTransactionRepository, never()).save(any());
    }

    @Test
    void adminCannotCompleteWithdrawalThatIsNotProcessing() {
        Withdrawal withdrawal = createProcessingWithdrawal();
        withdrawal.setStatus(WithdrawalStatus.REQUESTED);

        CompleteWithdrawalRequest request = new CompleteWithdrawalRequest(
                List.of(UUID.randomUUID()),
                "Valid evidence"
        );

        when(withdrawalRepository.findByIdForUpdate(99L))
                .thenReturn(Optional.of(withdrawal));

        assertThatThrownBy(() ->
                withdrawalService.complete(99L, request)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_WITHDRAWAL_STATE
                );

        verifyNoInteractions(transferEvidenceService);
        verify(withdrawalRepository, never()).save(any());
        verify(walletRepository, never()).save(any());
    }

    @Test
    void withdrawalRemainsProcessingWhenEvidenceSubmissionFails() {
        Withdrawal withdrawal = createProcessingWithdrawal();

        UUID evidenceId = UUID.randomUUID();

        CompleteWithdrawalRequest request = new CompleteWithdrawalRequest(
                List.of(evidenceId),
                "Evidence submission failure"
        );

        when(withdrawalRepository.findByIdForUpdate(99L))
                .thenReturn(Optional.of(withdrawal));
        when(currentUser.findCurrentUser()).thenReturn(user);

        doThrow(new AppException(ErrorCode.EVIDENCE_ALREADY_SUBMITTED))
                .when(transferEvidenceService)
                .attach(
                        EvidenceKind.WITHDRAWAL,
                        TransferEvidenceService.REF_WITHDRAWAL,
                        "99",
                        List.of(evidenceId),
                        "Evidence submission failure",
                        userId
                );

        assertThatThrownBy(() ->
                withdrawalService.complete(99L, request)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.EVIDENCE_ALREADY_SUBMITTED
                );

        assertThat(withdrawal.getStatus())
                .isEqualTo(WithdrawalStatus.PROCESSING);

        verify(withdrawalRepository, never()).save(any());
        verify(walletRepository, never()).save(any());
        verify(walletTransactionRepository, never()).save(any());
    }


    @Test
    void onlyClaimantCanViewAccountCompleteOrFailWithdrawal() {
        var withdrawal = createProcessingWithdrawal();
        withdrawal.setTransferClaim(null);
        withdrawal.setBankAccountNumber("0012345678");
        when(withdrawalRepository.findByIdForUpdate(99L)).thenReturn(Optional.of(withdrawal));
        when(currentUser.findCurrentUser()).thenReturn(user);
        assertThat(withdrawalService.getAdminDetail(99L).bankAccountNumber()).isNull();
        withdrawalService.claimTransfer(99L);
        var first = withdrawal.getTransferClaim();
        withdrawalService.claimTransfer(99L);
        assertThat(withdrawal.getTransferClaim()).isSameAs(first);
        user.setId(UUID.randomUUID());
        assertThatThrownBy(() -> withdrawalService.claimTransfer(99L)).isInstanceOf(AppException.class);
        assertThat(withdrawalService.getAdminDetail(99L).bankAccountNumber()).isNull();
        assertThatThrownBy(() -> withdrawalService.complete(99L, null)).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> withdrawalService.fail(99L, "failed")).isInstanceOf(AppException.class);
        withdrawal.setTransferClaim(TransferClaim.automated());
        assertThatThrownBy(() -> withdrawalService.claimTransfer(99L)).isInstanceOf(AppException.class);
        verifyNoInteractions(transferEvidenceService, walletRepository, audit);
    }

    private Withdrawal createProcessingWithdrawal() {
        Withdrawal withdrawal = new Withdrawal();
        withdrawal.setId(99L);
        withdrawal.setWalletId(wallet.getId());
        withdrawal.setAmount(BigDecimal.valueOf(200000));
        withdrawal.setStatus(WithdrawalStatus.PROCESSING);
        withdrawal.setTransferClaim(TransferClaim.acquire(null, userId));
        return withdrawal;
    }
}
