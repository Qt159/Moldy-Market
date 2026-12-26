package com.moldy.moldymarket.wallet.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.wallet.dto.response.WalletResponse;
import com.moldy.moldymarket.wallet.entity.Wallet;
import com.moldy.moldymarket.wallet.entity.WalletTransaction;
import com.moldy.moldymarket.wallet.enums.TransactionType;
import com.moldy.moldymarket.wallet.mapper.WalletMapper;
import com.moldy.moldymarket.wallet.repository.WalletRepository;
import com.moldy.moldymarket.wallet.repository.WalletTransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mapstruct.factory.Mappers;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WalletServiceTest {

    @Mock WalletRepository walletRepository;
    @Mock WalletTransactionRepository walletTransactionRepository;
    @Mock OrderFundsRepository orderFundsRepository;
    @Spy WalletMapper walletMapper = Mappers.getMapper(WalletMapper.class);
    @Mock OrderFundsRepository.SellerBalances balances;
    @Mock CurrentUser currentUser;
    @Mock
    TransferEvidenceService transferEvidenceService;

    @InjectMocks WalletService walletService;

    UUID userId = UUID.randomUUID();
    UUID otherUserId = UUID.randomUUID();
    User user;
    Wallet wallet;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setId(userId);
        wallet = new Wallet();
        wallet.setId(10L);
        wallet.setUserId(userId);
        wallet.setAvailableBalance(BigDecimal.valueOf(200000));
    }

    @Test
    void nonAdminCannotReadAnotherUsersWallet() {
        when(currentUser.findCurrentUser()).thenReturn(user);
        when(currentUser.hasRole("ADMIN")).thenReturn(false);

        assertThatThrownBy(() -> walletService.getWalletByUserId(otherUserId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);
        verifyNoInteractions(walletRepository);
    }

    @Test
    void adminCanReadAnotherUsersWallet() {
        Wallet otherWallet = new Wallet();
        otherWallet.setId(11L);
        otherWallet.setUserId(otherUserId);
        when(currentUser.findCurrentUser()).thenReturn(user);
        when(currentUser.hasRole("ADMIN")).thenReturn(true);
        when(walletRepository.findByUserId(otherUserId)).thenReturn(Optional.of(otherWallet));
        when(orderFundsRepository.getSellerBalances(otherUserId)).thenReturn(balances);
        when(balances.getHeldBalance()).thenReturn(BigDecimal.valueOf(500000));
        when(balances.getPendingSettlementBalance()).thenReturn(BigDecimal.valueOf(150000));

        WalletResponse result = walletService.getWalletByUserId(otherUserId);
        assertThat(result).isNotNull();
        assertThat(result.heldBalance()).isEqualByComparingTo("500000");
        assertThat(result.pendingSettlementBalance()).isEqualByComparingTo("150000");
    }

    @Test
    void getMyWalletReusesExistingWalletSafelyAndComputesHeldBalanceFromOrderFunds() {
        wallet.setPendingWithdrawBalance(BigDecimal.valueOf(50000));
        when(currentUser.findCurrentUser()).thenReturn(user);
        when(walletRepository.findFirstByUserIdOrderByIdAsc(userId)).thenReturn(Optional.of(wallet));
        when(orderFundsRepository.getSellerBalances(userId)).thenReturn(balances);
        when(balances.getHeldBalance()).thenReturn(BigDecimal.valueOf(350000));
        when(balances.getPendingSettlementBalance()).thenReturn(BigDecimal.valueOf(120000));

        WalletResponse result = walletService.getMyWallet();
        assertThat(result.userId()).isEqualTo(userId);
        assertThat(result.availableBalance()).isEqualByComparingTo("200000");
        assertThat(result.heldBalance()).isEqualByComparingTo("350000");
        assertThat(result.pendingSettlementBalance()).isEqualByComparingTo("120000");
        assertThat(result.pendingWithdrawBalance()).isEqualByComparingTo("50000");
        verify(walletRepository, never()).saveAndFlush(any());
    }

    @Test
    void creditDisputeRefundAddsBalanceAndRecordsRefundTransactionIdempotently() {
        UUID orderId = UUID.randomUUID();
        when(walletTransactionRepository.existsByIdempotencyKey("dispute-refund:" + orderId)).thenReturn(false);
        when(walletRepository.findFirstByUserIdOrderByIdAsc(userId)).thenReturn(Optional.of(wallet));
        when(walletRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(wallet));

        walletService.creditDisputeRefund(userId, orderId, "ORD-REF01", BigDecimal.valueOf(150000));

        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo(BigDecimal.valueOf(350000));
        verify(walletRepository).save(wallet);
        ArgumentCaptor<WalletTransaction> captor = ArgumentCaptor.forClass(WalletTransaction.class);
        verify(walletTransactionRepository).save(captor.capture());
        assertThat(captor.getValue().getTransactionType()).isEqualTo(TransactionType.REFUND);
        assertThat(captor.getValue().getAmount()).isEqualByComparingTo(BigDecimal.valueOf(150000));
        assertThat(captor.getValue().getIdempotencyKey()).isEqualTo("dispute-refund:" + orderId);
    }

    @Test
    void creditDisputeRefundSkipsDuplicateIdempotencyKey() {
        UUID orderId = UUID.randomUUID();
        when(walletTransactionRepository.existsByIdempotencyKey("dispute-refund:" + orderId)).thenReturn(true);

        walletService.creditDisputeRefund(userId, orderId, "ORD-REF01", BigDecimal.valueOf(150000));

        verifyNoInteractions(walletRepository);
        verify(walletTransactionRepository, never()).save(any());
    }

    @Test
    void sellerCancellationRefundCreditsBuyerWallet() {
        UUID orderId = UUID.randomUUID();
        BigDecimal amount = BigDecimal.valueOf(300000);

        when(walletRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(wallet));

        walletService.creditSellerCancellationRefund(
                userId,
                orderId,
                "ORD-001",
                amount
        );

        assertThat(wallet.getAvailableBalance())
                .isEqualByComparingTo("500000");

        assertThat(wallet.getHeldBalance())
                .isEqualByComparingTo("0");

        verify(walletRepository).save(wallet);

        ArgumentCaptor<WalletTransaction> captor =
                ArgumentCaptor.forClass(WalletTransaction.class);

        verify(walletTransactionRepository)
                .save(captor.capture());

        WalletTransaction transaction = captor.getValue();

        assertThat(transaction.getWalletId())
                .isEqualTo(wallet.getId());

        assertThat(transaction.getTransactionType())
                .isEqualTo(TransactionType.REFUND);

        assertThat(transaction.getAmount())
                .isEqualByComparingTo("300000");

        assertThat(transaction.getAvailableBalanceAfter())
                .isEqualByComparingTo("500000");

        assertThat(transaction.getReferenceType())
                .isEqualTo("SELLER_CANCEL_REFUND");

        assertThat(transaction.getReferenceId())
                .isEqualTo(orderId.toString());

        assertThat(transaction.getIdempotencyKey())
                .isEqualTo("seller-cancel-refund:" + orderId);

        verifyNoInteractions(transferEvidenceService);
    }
    @Test
    void sellerCancellationRefundSkipsDuplicateTransaction() {
        UUID orderId = UUID.randomUUID();
        BigDecimal amount = BigDecimal.valueOf(300000);

        String key = "seller-cancel-refund:" + orderId;

        wallet.setAvailableBalance(BigDecimal.valueOf(500000));

        WalletTransaction existing = WalletTransaction.create(
                wallet,
                TransactionType.REFUND,
                amount,
                "SELLER_CANCEL_REFUND",
                orderId.toString(),
                key,
                "Refund for seller-cancelled order ORD-001"
        );

        when(walletRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(wallet));

        when(walletTransactionRepository.findByIdempotencyKey(key))
                .thenReturn(Optional.of(existing));

        walletService.creditSellerCancellationRefund(
                userId,
                orderId,
                "ORD-001",
                amount
        );

        assertThat(wallet.getAvailableBalance())
                .isEqualByComparingTo("500000");

        verify(walletRepository, never()).save(any());

        verify(walletTransactionRepository, never())
                .save(any());
    }

    @Test
    void sellerCancellationRefundRejectsDifferentAmount() {
        UUID orderId = UUID.randomUUID();

        String key = "seller-cancel-refund:" + orderId;

        WalletTransaction existing = WalletTransaction.create(
                wallet,
                TransactionType.REFUND,
                BigDecimal.valueOf(300000),
                "SELLER_CANCEL_REFUND",
                orderId.toString(),
                key,
                "Existing refund"
        );

        when(walletRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(wallet));

        when(walletTransactionRepository.findByIdempotencyKey(key))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() ->
                walletService.creditSellerCancellationRefund(
                        userId,
                        orderId,
                        "ORD-001",
                        BigDecimal.valueOf(500000)
                )
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
                );

        assertThat(wallet.getAvailableBalance())
                .isEqualByComparingTo("200000");

        verify(walletRepository, never()).save(any());

        verify(walletTransactionRepository, never())
                .save(any());
    }

    @Test
    void sellerCancellationRefundRejectsInvalidAmount() {
        UUID orderId = UUID.randomUUID();

        BigDecimal[] invalidAmounts = {
                null,
                BigDecimal.ZERO,
                BigDecimal.valueOf(-100000)
        };

        for (BigDecimal amount : invalidAmounts) {
            assertThatThrownBy(() ->
                    walletService.creditSellerCancellationRefund(
                            userId,
                            orderId,
                            "ORD-001",
                            amount
                    )
            )
                    .isInstanceOf(AppException.class)
                    .hasFieldOrPropertyWithValue(
                            "errorCode",
                            ErrorCode.INVALID_REQUEST
                    );
        }

        verifyNoInteractions(
                walletRepository,
                walletTransactionRepository
        );
    }

    @Test
    void sellerCancellationRefundRejectsPreviouslyDisputedRefund() {
        UUID orderId = UUID.randomUUID();

        when(walletRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(wallet));

        when(walletTransactionRepository.existsByIdempotencyKey(
                "dispute-refund:" + orderId
        )).thenReturn(true);

        assertThatThrownBy(() ->
                walletService.creditSellerCancellationRefund(
                        userId,
                        orderId,
                        "ORD-001",
                        BigDecimal.valueOf(300000)
                )
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
                );

        assertThat(wallet.getAvailableBalance())
                .isEqualByComparingTo("200000");

        verify(walletRepository, never()).save(any());

        verify(walletTransactionRepository, never())
                .save(any());
    }

    @Test
    void sellerCancellationRefundSupportsMultipleOrders() {
        UUID firstOrderId = UUID.randomUUID();
        UUID secondOrderId = UUID.randomUUID();

        when(walletRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(wallet));

        walletService.creditSellerCancellationRefund(
                userId,
                firstOrderId,
                "ORD-001",
                BigDecimal.valueOf(300000)
        );

        walletService.creditSellerCancellationRefund(
                userId,
                secondOrderId,
                "ORD-002",
                BigDecimal.valueOf(500000)
        );

        assertThat(wallet.getAvailableBalance())
                .isEqualByComparingTo("1000000");

        verify(walletRepository, times(2)).save(wallet);

        ArgumentCaptor<WalletTransaction> captor =
                ArgumentCaptor.forClass(WalletTransaction.class);

        verify(walletTransactionRepository, times(2))
                .save(captor.capture());

        assertThat(captor.getAllValues())
                .extracting(WalletTransaction::getIdempotencyKey)
                .containsExactly(
                        "seller-cancel-refund:" + firstOrderId,
                        "seller-cancel-refund:" + secondOrderId
                );
    }
}
