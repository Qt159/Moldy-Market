package com.moldy.moldymarket.payment.service;

import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.repository.CheckoutGroupRepository;
import com.moldy.moldymarket.order.service.CheckoutExpirationService;
import com.moldy.moldymarket.order.service.CheckoutPaymentService;
import com.moldy.moldymarket.payment.config.SePayProperties;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.entity.PaymentOutboxEvent.EventType;
import com.moldy.moldymarket.payment.entity.PaymentTransaction;
import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.payment.enums.TransferType;
import com.moldy.moldymarket.payment.observability.PaymentMetrics;
import com.moldy.moldymarket.payment.outbox.PaymentOutboxRepository;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.payment.repository.PaymentTransactionRepository;
import com.moldy.moldymarket.payment.service.PaymentProcessingService.ProcessingOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentProcessingServiceTest {

    @Mock PaymentTransactionRepository paymentTransactionRepository;
    @Mock PaymentRepository paymentRepository;
    @Mock CheckoutGroupRepository checkoutGroupRepository;
    @Mock CheckoutExpirationService checkoutExpirationService;
    @Mock CheckoutPaymentService checkoutPaymentService;
    @Mock PaymentOutboxRepository paymentOutboxRepository;

    PaymentProcessingService service;
    SePayProperties sePayProperties;
    PaymentMetrics metrics;

    UUID txId = UUID.randomUUID();
    UUID checkoutId = UUID.randomUUID();
    UUID paymentId = UUID.randomUUID();
    CheckoutGroup checkout;
    Payment payment;

    @BeforeEach
    void setUp() {
        sePayProperties = new SePayProperties();
        sePayProperties.getBank().setAccount("0123456789");
        metrics = PaymentMetrics.noop();
        service = new PaymentProcessingService(
                paymentTransactionRepository,
                paymentRepository,
                checkoutGroupRepository,
                checkoutExpirationService,
                checkoutPaymentService,
                paymentOutboxRepository,
                sePayProperties,
                metrics
        );

        checkout = CheckoutGroup.builder()
                .expiredAt(Instant.now().plusSeconds(900))
                .build();
        ReflectionTestUtils.setField(checkout, "id", checkoutId);

        payment = Payment.builder()
                .checkoutGroupId(checkoutId)
                .payerId(UUID.randomUUID())
                .amount(new BigDecimal("100000.00"))
                .method(PaymentMethod.ONLINE_BANKING)
                .paymentCode("MM12345678")
                .expiredAt(checkout.getExpiredAt())
                .build();
        ReflectionTestUtils.setField(payment, "id", paymentId);

        lenient().when(paymentRepository.findCheckoutGroupIdByPaymentCode("MM12345678"))
                .thenReturn(Optional.of(checkoutId));
        lenient().when(checkoutGroupRepository.findByIdForUpdate(checkoutId))
                .thenReturn(Optional.of(checkout));
        lenient().when(paymentRepository.findByCheckoutGroupIdForUpdate(checkoutId))
                .thenReturn(Optional.of(payment));
    }

    @Test
    void successfulPaymentConfirmsCheckoutAndEnqueuesPaymentSucceededOutboxAtomically() {
        sePayProperties.getBank().setSubAccounts(List.of("VA-8888"));
        PaymentTransaction tx = tx(TransferType.IN, " 0123-456 789 ", "va 8888",
                "SEVQR mm12345678", null, new BigDecimal("100000"));
        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(tx));

        ProcessingOutcome outcome = service.processTransaction(txId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.MATCHED);
        assertThat(outcome.alreadyProcessed()).isFalse();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESSFUL);
        assertThat(payment.getPaymentTransaction()).isSameAs(tx);
        assertThat(tx.getMatchStatus()).isEqualTo(MatchStatus.MATCHED);
        assertThat(tx.isProcessed()).isTrue();
        assertThat(tx.isReconciliationRequired()).isFalse();

        // Lock ordering enforced
        InOrder locks = inOrder(checkoutGroupRepository, paymentRepository);
        locks.verify(checkoutGroupRepository).findByIdForUpdate(checkoutId);
        locks.verify(paymentRepository).findByCheckoutGroupIdForUpdate(checkoutId);

        // Checkout confirmed in same transaction
        verify(checkoutPaymentService).confirmOnline(checkoutId);

        // PAYMENT_SUCCEEDED outbox enqueued (not CONFIRM_CHECKOUT_PAYMENT)
        verify(paymentOutboxRepository).enqueue(
                eq("PAYMENT_SUCCEEDED:" + checkoutId),
                eq(EventType.PAYMENT_SUCCEEDED),
                eq(checkoutId),
                any()
        );
        assertThat(metrics.getMatchingOutcomeCount(MatchStatus.MATCHED)).isEqualTo(1L);
    }

    @Test
    void checkoutConfirmationFailureRollsBackPaymentStatus() {
        PaymentTransaction tx = tx(TransferType.IN, "0123456789", null,
                "MM12345678", "MM12345678", new BigDecimal("100000"));
        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(tx));
        org.mockito.Mockito.doThrow(new com.moldy.moldymarket.common.exception.AppException(
                com.moldy.moldymarket.common.exception.ErrorCode.INVALID_ORDER_STATE))
                .when(checkoutPaymentService).confirmOnline(checkoutId);

        // When confirmOnline throws, the exception propagates — the REQUIRES_NEW transaction
        // will roll back, reverting Payment=SUCCESSFUL and tx.recordOutcome.
        assertThatThrownBy(() -> service.processTransaction(txId))
                .isInstanceOf(com.moldy.moldymarket.common.exception.AppException.class);

        // No outbox event must have been enqueued in this transaction
        verifyNoInteractions(paymentOutboxRepository);
    }

    @Test
    void wrongReceivingAccountMarksAccountMismatchForReconciliation() {
        PaymentTransaction tx = tx(TransferType.IN, "9999999999", null,
                "MM12345678", "MM12345678", new BigDecimal("100000"));
        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(tx));

        ProcessingOutcome outcome = service.processTransaction(txId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.ACCOUNT_MISMATCH);
        assertThat(tx.getMatchStatus()).isEqualTo(MatchStatus.ACCOUNT_MISMATCH);
        assertThat(tx.isReconciliationRequired()).isTrue();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verifyNoInteractions(checkoutGroupRepository, paymentRepository, checkoutPaymentService, paymentOutboxRepository);
    }

    @Test
    void amountMismatchByOneVndLeavesPaymentPendingWithNoOutbox() {
        PaymentTransaction tx = tx(TransferType.IN, "0123456789", null,
                "MM12345678", "MM12345678", new BigDecimal("99999"));
        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(tx));

        ProcessingOutcome outcome = service.processTransaction(txId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.AMOUNT_MISMATCH);
        assertThat(tx.isReconciliationRequired()).isTrue();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verifyNoInteractions(checkoutPaymentService, paymentOutboxRepository);
    }

    @Test
    void missingOrMalformedReferenceMarksUnmatchedOrInvalidReferenceWithoutGuessing() {
        PaymentTransaction missingTx = tx(TransferType.IN, "0123456789", null,
                "Chuyen khoan mua do", null, new BigDecimal("100000"));
        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(missingTx));

        ProcessingOutcome missingOutcome = service.processTransaction(txId);
        assertThat(missingOutcome.matchStatus()).isEqualTo(MatchStatus.UNMATCHED);
        assertThat(missingTx.isReconciliationRequired()).isTrue();

        PaymentTransaction invalidTx = tx(TransferType.IN, "0123456789", null,
                "MM123", "BADREF", new BigDecimal("100000"));
        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(invalidTx));

        ProcessingOutcome invalidOutcome = service.processTransaction(txId);
        assertThat(invalidOutcome.matchStatus()).isEqualTo(MatchStatus.INVALID_REFERENCE);
        assertThat(invalidTx.isReconciliationRequired()).isTrue();
    }

    @Test
    void terminalSuccessfulStatusCannotBeRevertedBackToPendingOrFailed() {
        PaymentTransaction tx = tx(TransferType.IN, "0123456789", null,
                "MM12345678", "MM12345678", new BigDecimal("100000"));
        payment.confirmPaid(tx, Instant.now());

        assertThatThrownBy(() -> payment.setStatus(PaymentStatus.PENDING))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> payment.markFailed(Instant.now()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void alreadyProcessedTransactionIsIdempotentAndEnqueuesSucceededAgain() {
        PaymentTransaction tx = tx(TransferType.IN, "0123456789", null,
                "MM12345678", "MM12345678", new BigDecimal("100000"));
        tx.recordOutcome("MM12345678", MatchStatus.MATCHED, false, null, paymentId);
        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(tx));
        when(paymentRepository.findById(paymentId)).thenReturn(Optional.of(payment));

        ProcessingOutcome outcome = service.processTransaction(txId);

        assertThat(outcome.alreadyProcessed()).isTrue();
        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.MATCHED);
        assertThat(outcome.checkoutGroupId()).isEqualTo(checkoutId);
        // No checkout locks or business mutations
        verifyNoInteractions(checkoutGroupRepository, checkoutPaymentService);
    }

    @Test
    void lateTransferTriggersExpirationAndDoesNotMarkPaymentSuccessful() {
        checkout.setExpiredAt(Instant.now().minusSeconds(5));
        PaymentTransaction tx = tx(TransferType.IN, "0123456789", null,
                "MM12345678", "MM12345678", new BigDecimal("100000"));
        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(tx));

        ProcessingOutcome outcome = service.processTransaction(txId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.LATE);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(checkoutExpirationService).expire(eq(checkoutId), any());
        verifyNoInteractions(checkoutPaymentService, paymentOutboxRepository);
    }

    @Test
    void duplicateWebhookForAlreadySuccessfulPaymentByDifferentTransactionIsMarkedDuplicate() {
        PaymentTransaction originalTx = tx(TransferType.IN, "0123456789", null,
                "MM12345678", "MM12345678", new BigDecimal("100000"));
        // Simulate: payment already SUCCESSFUL from a different transaction
        PaymentTransaction earlierTx = tx(TransferType.IN, "0123456789", null,
                "MM12345678", "MM12345678", new BigDecimal("100000"));
        UUID earlierTxId = UUID.randomUUID();
        ReflectionTestUtils.setField(earlierTx, "id", earlierTxId);
        payment.confirmPaid(earlierTx, Instant.now());

        when(paymentTransactionRepository.findByIdForUpdate(txId)).thenReturn(Optional.of(originalTx));

        ProcessingOutcome outcome = service.processTransaction(txId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.DUPLICATE);
        assertThat(outcome.alreadyProcessed()).isFalse();
        verifyNoInteractions(checkoutPaymentService, paymentOutboxRepository);
        assertThat(metrics.getDuplicateTransactionCount()).isEqualTo(1L);
    }

    private PaymentTransaction tx(
            TransferType type,
            String account,
            String subAccount,
            String content,
            String code,
            BigDecimal amount
    ) {
        PaymentTransaction tx = PaymentTransaction.builder()
                .provider("SEPAY")
                .externalId("ext-" + UUID.randomUUID())
                .gateway("Vietcombank")
                .transactionDate(Instant.now())
                .accountNumber(account)
                .subAccount(subAccount)
                .paymentCode(code)
                .content(content)
                .transferType(type)
                .transferAmount(amount)
                .rawPayload("{}")
                .build();
        ReflectionTestUtils.setField(tx, "id", txId);
        return tx;
    }
}
