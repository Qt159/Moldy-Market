package com.moldy.moldymarket.payment.service;

import com.moldy.moldymarket.adminaudit.AdminAuditEntry.Action;
import com.moldy.moldymarket.adminaudit.AdminAuditService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.payment.dto.request.RefundPaymentTransactionRequest;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.entity.PaymentTransaction;
import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.TransferType;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.payment.repository.PaymentTransactionRepository;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.wallet.service.WalletService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminPaymentTransactionServiceTest {

    @Mock
    private PaymentTransactionRepository paymentTransactionRepository;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private WalletService walletService;

    @Mock
    private AdminAuditService adminAuditService;

    @InjectMocks
    private AdminPaymentTransactionService service;

    @Test
    void contentOnlyTransferUsesResolvedPayerForListingAndRefundExactlyOnce() {
        UUID paymentId = UUID.randomUUID();
        UUID payerId = UUID.randomUUID();
        UUID txId = UUID.randomUUID();
        Payment payment = Payment.builder().paymentCode("MM12345678").payerId(payerId)
                .checkoutGroupId(UUID.randomUUID()).method(PaymentMethod.ONLINE_BANKING)
                .amount(BigDecimal.TEN).build();
        ReflectionTestUtils.setField(payment, "id", paymentId);
        PaymentTransaction tx = PaymentTransaction.builder().transferType(TransferType.IN)
                .content("Payment MM12345678").transferAmount(BigDecimal.ONE).build();
        ReflectionTestUtils.setField(tx, "id", txId);
        tx.recordOutcome("MM12345678", MatchStatus.AMOUNT_MISMATCH, true, "Wrong amount", paymentId);
        var page = PageRequest.of(0, 20);
        when(paymentTransactionRepository.findPendingReconciliation(null, page))
                .thenReturn(new PageImpl<>(List.of(tx)));
        when(paymentRepository.findAllById(List.of(paymentId))).thenReturn(List.of(payment));
        var row = service.listTransactions(null, true, page).content().get(0);
        assertThat(row.payerId()).isEqualTo(payerId);
        assertThat(row.checkoutGroupId()).isEqualTo(payment.getCheckoutGroupId());
        assertThat(row.paymentCode()).isEqualTo("MM12345678");

        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(tx));
        when(paymentRepository.findById(paymentId)).thenReturn(Optional.of(payment));
        assertThatThrownBy(() -> service.refundToBuyerWallet(txId,
                new RefundPaymentTransactionRequest(UUID.randomUUID(), null)))
                .isInstanceOf(AppException.class);
        verifyNoInteractions(userRepository, walletService);
        assertThat(service.refundToBuyerWallet(txId, null).payerId()).isEqualTo(payerId);
        assertThat(tx.isReconciliationRequired()).isFalse();
        assertThat(tx.getReconciledAt()).isNotNull();
        assertThat(tx.getMatchStatus()).isEqualTo(MatchStatus.REFUNDED);
        assertThatThrownBy(() -> service.refundToBuyerWallet(txId, null)).isInstanceOf(AppException.class);
        verify(walletService).creditPaymentTransactionRefund(payerId, txId, "MM12345678", BigDecimal.ONE);
    }

    @Test
    void brokenResolvedLinkCannotBeOverriddenWithManualBuyer() {
        var id = UUID.randomUUID();
        var tx = PaymentTransaction.builder().resolvedPaymentId(UUID.randomUUID())
                .transferType(TransferType.IN).transferAmount(BigDecimal.TEN).matchStatus(MatchStatus.LATE).build();
        when(paymentTransactionRepository.findByIdForUpdate(id)).thenReturn(Optional.of(tx));
        assertThatThrownBy(() -> service.refundToBuyerWallet(id,
                new RefundPaymentTransactionRequest(UUID.randomUUID(), null)))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_NOT_EXISTED));
        verifyNoInteractions(userRepository, walletService, adminAuditService);
    }

    @Test
    void accountMismatchCanBeReviewedButNotRefunded() {
        var tx = PaymentTransaction.builder().transferType(TransferType.IN)
                .transferAmount(BigDecimal.ONE).build();
        tx.recordOutcome(null, MatchStatus.ACCOUNT_MISMATCH, true, "Wrong account", null);
        var page = PageRequest.of(0, 20);
        when(paymentTransactionRepository.findPendingReconciliation(MatchStatus.ACCOUNT_MISMATCH, page))
                .thenReturn(new PageImpl<>(List.of(tx)));
        assertThat(service.listTransactions(MatchStatus.ACCOUNT_MISMATCH, true, page).content()).hasSize(1);
        var id = UUID.randomUUID();
        when(paymentTransactionRepository.findByIdForUpdate(id)).thenReturn(Optional.of(tx));
        assertThatThrownBy(() -> service.refundToBuyerWallet(id, null))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_PAYMENT_STATE));
        verifyNoInteractions(walletService);
    }

    @Test
    void listTransactions_filtersByStatusAndAttachesCheckoutAndPayer() {
        UUID txId = UUID.randomUUID();
        UUID checkoutId = UUID.randomUUID();
        UUID payerId = UUID.randomUUID();

        PaymentTransaction tx = PaymentTransaction.builder()
                .provider("sepay")
                .externalId("ext-late-1")
                .gateway("MB")
                .accountNumber("123456")
                .paymentCode("MMAB12CD34")
                .content("MMAB12CD34")
                .transferType(TransferType.IN)
                .transferAmount(BigDecimal.valueOf(450_000))
                .matchStatus(MatchStatus.LATE)
                .transactionDate(Instant.now())
                .build();
        ReflectionTestUtils.setField(tx, "id", txId);

        Payment payment = Payment.builder()
                .checkoutGroupId(checkoutId)
                .payerId(payerId)
                .paymentCode("MMAB12CD34")
                .amount(BigDecimal.valueOf(450_000))
                .method(PaymentMethod.ONLINE_BANKING)
                .build();

        var pageable = PageRequest.of(0, 20);
        when(paymentTransactionRepository.findByMatchStatus(MatchStatus.LATE, pageable))
                .thenReturn(new PageImpl<>(List.of(tx), pageable, 1));
        when(paymentRepository.findAllByPaymentCodeIn(List.of("MMAB12CD34")))
                .thenReturn(List.of(payment));

        var result = service.listTransactions(MatchStatus.LATE, false, pageable);

        assertThat(result.content()).hasSize(1);
        assertThat(result.content().get(0).id()).isEqualTo(txId);
        assertThat(result.content().get(0).checkoutGroupId()).isEqualTo(checkoutId);
        assertThat(result.content().get(0).payerId()).isEqualTo(payerId);
        assertThat(result.content().get(0).matchStatus()).isEqualTo(MatchStatus.LATE);
    }

    @Test
    void refundToBuyerWallet_creditsLinkedPayerMarksRefundedAndAuditsForLateTransfer() {
        UUID txId = UUID.randomUUID();
        UUID checkoutId = UUID.randomUUID();
        UUID payerId = UUID.randomUUID();

        PaymentTransaction tx = PaymentTransaction.builder()
                .provider("sepay")
                .externalId("ext-late-2")
                .gateway("MB")
                .accountNumber("123456")
                .paymentCode("MM99887766")
                .content("MM99887766")
                .transferType(TransferType.IN)
                .transferAmount(BigDecimal.valueOf(720_000))
                .matchStatus(MatchStatus.LATE)
                .transactionDate(Instant.now())
                .build();
        ReflectionTestUtils.setField(tx, "id", txId);

        Payment payment = Payment.builder()
                .checkoutGroupId(checkoutId)
                .payerId(payerId)
                .paymentCode("MM99887766")
                .amount(BigDecimal.valueOf(720_000))
                .method(PaymentMethod.ONLINE_BANKING)
                .build();

        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(tx));
        when(paymentRepository.findByPaymentCode("MM99887766")).thenReturn(Optional.of(payment));

        var response = service.refundToBuyerWallet(
                txId, new RefundPaymentTransactionRequest(null, "Late transfer refunded to wallet"));

        assertThat(tx.getMatchStatus()).isEqualTo(MatchStatus.REFUNDED);
        assertThat(tx.getDescription()).isEqualTo("Late transfer refunded to wallet");
        assertThat(response.matchStatus()).isEqualTo(MatchStatus.REFUNDED);
        assertThat(response.payerId()).isEqualTo(payerId);
        verify(walletService).creditPaymentTransactionRefund(
                payerId, txId, "MM99887766", BigDecimal.valueOf(720_000));
        verify(adminAuditService).record(Action.PAYMENT_TX_REFUND, txId, MatchStatus.LATE, MatchStatus.REFUNDED);
    }

    @Test
    void refundToBuyerWallet_rejectsMatchedOrAlreadyRefundedTransactions() {
        UUID txId = UUID.randomUUID();
        PaymentTransaction matchedTx = PaymentTransaction.builder()
                .provider("sepay")
                .externalId("ext-ok-1")
                .gateway("MB")
                .accountNumber("123456")
                .paymentCode("MM11223344")
                .content("MM11223344")
                .transferType(TransferType.IN)
                .transferAmount(BigDecimal.valueOf(100_000))
                .matchStatus(MatchStatus.MATCHED)
                .transactionDate(Instant.now())
                .build();
        ReflectionTestUtils.setField(matchedTx, "id", txId);

        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(matchedTx));

        assertThatThrownBy(() -> service.refundToBuyerWallet(txId, null))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_PAYMENT_STATE);
        verifyNoInteractions(walletService, adminAuditService);
    }

    @Test
    void refundToBuyerWallet_requiresValidExplicitBuyerForUnmatchedTransfer() {
        UUID txId = UUID.randomUUID();
        UUID targetBuyerId = UUID.randomUUID();
        PaymentTransaction unmatchedTx = PaymentTransaction.builder()
                .provider("sepay")
                .externalId("ext-unmatched-1")
                .gateway("MB")
                .accountNumber("123456")
                .content("chuyen nham khong co ma")
                .transferType(TransferType.IN)
                .transferAmount(BigDecimal.valueOf(300_000))
                .matchStatus(MatchStatus.UNMATCHED)
                .transactionDate(Instant.now())
                .build();
        ReflectionTestUtils.setField(unmatchedTx, "id", txId);

        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(unmatchedTx));

        assertThatThrownBy(() -> service.refundToBuyerWallet(txId, null))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);

        when(userRepository.existsById(targetBuyerId)).thenReturn(true);
        var response = service.refundToBuyerWallet(
                txId, new RefundPaymentTransactionRequest(targetBuyerId, "Verified bank slip"));

        assertThat(response.matchStatus()).isEqualTo(MatchStatus.REFUNDED);
        assertThat(response.payerId()).isEqualTo(targetBuyerId);
        verify(walletService).creditPaymentTransactionRefund(
                targetBuyerId, txId, null, BigDecimal.valueOf(300_000));
        verify(adminAuditService).record(Action.PAYMENT_TX_REFUND, txId, MatchStatus.UNMATCHED, MatchStatus.REFUNDED);
    }
}
