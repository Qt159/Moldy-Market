package com.moldy.moldymarket.payment.matching;

import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
import com.moldy.moldymarket.order.repository.CheckoutGroupRepository;
import com.moldy.moldymarket.payment.config.SePayProperties;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.entity.PaymentTransaction;
import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.payment.enums.TransferType;
import com.moldy.moldymarket.payment.observability.PaymentMetrics;
import com.moldy.moldymarket.payment.outbox.PaymentOutboxRepository;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.payment.repository.PaymentTransactionRepository;
import com.moldy.moldymarket.payment.service.PaymentProcessingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Comprehensive test suite for PAY-002: Payment Matching Logic
 * Tests account matching, amount matching, reference parsing, and edge cases.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("PAY-002: Payment Matching Edge Cases")
class PaymentMatchingEdgeCasesTest {

    @Mock
    private PaymentTransactionRepository paymentTransactionRepository;
    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private CheckoutGroupRepository checkoutGroupRepository;
    @Mock
    private com.moldy.moldymarket.order.service.CheckoutExpirationService checkoutExpirationService;
    @Mock
    private com.moldy.moldymarket.order.service.CheckoutPaymentService checkoutPaymentService;
    @Mock
    private PaymentOutboxRepository paymentOutboxRepository;
    @Mock
    private PaymentMetrics paymentMetrics;

    private SePayProperties sePayProperties;
    private PaymentProcessingService processingService;

    @BeforeEach
    void setUp() {
        sePayProperties = new SePayProperties();
        sePayProperties.getBank().setAccount("1234567890");
        sePayProperties.getBank().setName("MB");

        processingService = new PaymentProcessingService(
                paymentTransactionRepository,
                paymentRepository,
                checkoutGroupRepository,
                checkoutExpirationService,
                checkoutPaymentService,
                paymentOutboxRepository,
                sePayProperties,
                paymentMetrics
        );
    }

    @Test
    @DisplayName("Should match transfer with exact amount")
    void matchExactAmount() {
        UUID checkoutId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();

        PaymentTransaction tx = createTransaction(transactionId, "MM12345678", new BigDecimal("100000.00"));
        Payment payment = createPayment(checkoutId, "MM12345678", new BigDecimal("100000.00"));
        CheckoutGroup checkout = createCheckout(checkoutId, CheckoutGroupStatus.PENDING_PAYMENT);

        when(paymentTransactionRepository.findByIdForUpdate(transactionId)).thenReturn(Optional.of(tx));
        when(paymentRepository.findCheckoutGroupIdByPaymentCode("MM12345678")).thenReturn(Optional.of(checkoutId));
        when(checkoutGroupRepository.findByIdForUpdate(checkoutId)).thenReturn(Optional.of(checkout));
        when(paymentRepository.findByCheckoutGroupIdForUpdate(checkoutId)).thenReturn(Optional.of(payment));

        var outcome = processingService.processTransaction(transactionId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.MATCHED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESSFUL);
        verify(paymentMetrics).recordMatchingOutcome(MatchStatus.MATCHED);
    }

    @Test
    @DisplayName("Should reject transfer with 1 VND amount mismatch")
    void rejectOneVndMismatch() {
        UUID checkoutId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();

        PaymentTransaction tx = createTransaction(transactionId, "MM12345678", new BigDecimal("100000.00"));
        Payment payment = createPayment(checkoutId, "MM12345678", new BigDecimal("100001.00"));
        CheckoutGroup checkout = createCheckout(checkoutId, CheckoutGroupStatus.PENDING_PAYMENT);

        when(paymentTransactionRepository.findByIdForUpdate(transactionId)).thenReturn(Optional.of(tx));
        when(paymentRepository.findCheckoutGroupIdByPaymentCode("MM12345678")).thenReturn(Optional.of(checkoutId));
        when(checkoutGroupRepository.findByIdForUpdate(checkoutId)).thenReturn(Optional.of(checkout));
        when(paymentRepository.findByCheckoutGroupIdForUpdate(checkoutId)).thenReturn(Optional.of(payment));

        var outcome = processingService.processTransaction(transactionId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.AMOUNT_MISMATCH);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(paymentMetrics).recordMatchingOutcome(MatchStatus.AMOUNT_MISMATCH);
    }

    @Test
    @DisplayName("Should match account number with leading/trailing spaces")
    void matchAccountWithSpaces() {
        UUID checkoutId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();

        PaymentTransaction tx = createTransaction(transactionId, "MM12345678", new BigDecimal("100000.00"));
        tx.setAccountNumber("  1234567890  "); // Spaces around account number
        Payment payment = createPayment(checkoutId, "MM12345678", new BigDecimal("100000.00"));
        CheckoutGroup checkout = createCheckout(checkoutId, CheckoutGroupStatus.PENDING_PAYMENT);

        when(paymentTransactionRepository.findByIdForUpdate(transactionId)).thenReturn(Optional.of(tx));
        when(paymentRepository.findCheckoutGroupIdByPaymentCode("MM12345678")).thenReturn(Optional.of(checkoutId));
        when(checkoutGroupRepository.findByIdForUpdate(checkoutId)).thenReturn(Optional.of(checkout));
        when(paymentRepository.findByCheckoutGroupIdForUpdate(checkoutId)).thenReturn(Optional.of(payment));

        var outcome = processingService.processTransaction(transactionId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.MATCHED);
    }

    @Test
    @DisplayName("Should reject wrong receiving account")
    void rejectWrongAccount() {
        UUID transactionId = UUID.randomUUID();

        PaymentTransaction tx = createTransaction(transactionId, "MM12345678", new BigDecimal("100000.00"));
        tx.setAccountNumber("9999999999"); // Wrong account

        when(paymentTransactionRepository.findByIdForUpdate(transactionId)).thenReturn(Optional.of(tx));

        var outcome = processingService.processTransaction(transactionId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.ACCOUNT_MISMATCH);
        verify(paymentMetrics).recordMatchingOutcome(MatchStatus.ACCOUNT_MISMATCH);
    }

    @Test
    @DisplayName("Should handle missing transfer reference")
    void handleMissingReference() {
        UUID transactionId = UUID.randomUUID();

        PaymentTransaction tx = createTransaction(transactionId, null, new BigDecimal("100000.00"));
        tx.setContent("Chuyen tien khong co ma"); // No payment code

        when(paymentTransactionRepository.findByIdForUpdate(transactionId)).thenReturn(Optional.of(tx));

        var outcome = processingService.processTransaction(transactionId);

        assertThat(outcome.matchStatus()).isIn(MatchStatus.UNMATCHED, MatchStatus.INVALID_REFERENCE);
        verify(paymentMetrics).recordMatchingOutcome(any(MatchStatus.class));
    }

    @Test
    @DisplayName("Should parse reference from transfer content")
    void parseReferenceFromContent() {
        UUID checkoutId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();

        PaymentTransaction tx = createTransaction(transactionId, null, new BigDecimal("100000.00"));
        tx.setContent("Thanh toan don hang MM12345678 cho moldy market"); // Code in content
        Payment payment = createPayment(checkoutId, "MM12345678", new BigDecimal("100000.00"));
        CheckoutGroup checkout = createCheckout(checkoutId, CheckoutGroupStatus.PENDING_PAYMENT);

        when(paymentTransactionRepository.findByIdForUpdate(transactionId)).thenReturn(Optional.of(tx));
        when(paymentRepository.findCheckoutGroupIdByPaymentCode("MM12345678")).thenReturn(Optional.of(checkoutId));
        when(checkoutGroupRepository.findByIdForUpdate(checkoutId)).thenReturn(Optional.of(checkout));
        when(paymentRepository.findByCheckoutGroupIdForUpdate(checkoutId)).thenReturn(Optional.of(payment));

        var outcome = processingService.processTransaction(transactionId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.MATCHED);
    }

    @Test
    @DisplayName("Should ignore outgoing transfers")
    void ignoreOutgoingTransfers() {
        UUID transactionId = UUID.randomUUID();

        PaymentTransaction tx = createTransaction(transactionId, "MM12345678", new BigDecimal("100000.00"));
        tx.setTransferType(TransferType.OUT); // Outgoing transfer

        when(paymentTransactionRepository.findByIdForUpdate(transactionId)).thenReturn(Optional.of(tx));

        var outcome = processingService.processTransaction(transactionId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.IGNORED);
        verify(paymentMetrics).recordMatchingOutcome(MatchStatus.IGNORED);
    }

    @Test
    @DisplayName("Should handle duplicate transaction for same payment")
    void handleDuplicateTransaction() {
        UUID checkoutId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();
        UUID existingTxId = UUID.randomUUID();

        PaymentTransaction existingTx = createTransaction(existingTxId, "MM12345678", new BigDecimal("100000.00"));
        PaymentTransaction newTx = createTransaction(transactionId, "MM12345678", new BigDecimal("100000.00"));
        
        Payment payment = createPayment(checkoutId, "MM12345678", new BigDecimal("100000.00"));
        payment.setStatus(PaymentStatus.SUCCESSFUL);
        payment.setPaymentTransaction(existingTx);
        
        CheckoutGroup checkout = createCheckout(checkoutId, CheckoutGroupStatus.PAID);

        when(paymentTransactionRepository.findByIdForUpdate(transactionId)).thenReturn(Optional.of(newTx));
        when(paymentRepository.findCheckoutGroupIdByPaymentCode("MM12345678")).thenReturn(Optional.of(checkoutId));
        when(checkoutGroupRepository.findByIdForUpdate(checkoutId)).thenReturn(Optional.of(checkout));
        when(paymentRepository.findByCheckoutGroupIdForUpdate(checkoutId)).thenReturn(Optional.of(payment));

        var outcome = processingService.processTransaction(transactionId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.DUPLICATE);
        verify(paymentMetrics).recordMatchingOutcome(MatchStatus.DUPLICATE);
        verify(paymentMetrics).recordDuplicateTransaction();
    }

    @Test
    @DisplayName("Should handle late payment after checkout expired")
    void handleLatePayment() {
        UUID checkoutId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();

        PaymentTransaction tx = createTransaction(transactionId, "MM12345678", new BigDecimal("100000.00"));
        Payment payment = createPayment(checkoutId, "MM12345678", new BigDecimal("100000.00"));
        CheckoutGroup checkout = createCheckout(checkoutId, CheckoutGroupStatus.EXPIRED);
        checkout.setExpiredAt(Instant.now().minusSeconds(3600)); // Expired 1 hour ago

        when(paymentTransactionRepository.findByIdForUpdate(transactionId)).thenReturn(Optional.of(tx));
        when(paymentRepository.findCheckoutGroupIdByPaymentCode("MM12345678")).thenReturn(Optional.of(checkoutId));
        when(checkoutGroupRepository.findByIdForUpdate(checkoutId)).thenReturn(Optional.of(checkout));
        when(paymentRepository.findByCheckoutGroupIdForUpdate(checkoutId)).thenReturn(Optional.of(payment));

        var outcome = processingService.processTransaction(transactionId);

        assertThat(outcome.matchStatus()).isEqualTo(MatchStatus.LATE);
        verify(paymentMetrics).recordMatchingOutcome(MatchStatus.LATE);
    }

    private PaymentTransaction createTransaction(UUID id, String paymentCode, BigDecimal amount) {
        return PaymentTransaction.builder()
                .id(id)
                .provider("SEPAY")
                .externalId("TX" + System.currentTimeMillis())
                .gateway("MB")
                .accountNumber("1234567890")
                .transferType(TransferType.IN)
                .transferAmount(amount)
                .paymentCode(paymentCode)
                .content("Transfer content " + paymentCode)
                .transactionDate(Instant.now())
                .processed(false)
                .build();
    }

    private Payment createPayment(UUID checkoutId, String paymentCode, BigDecimal amount) {
        Payment payment = Payment.builder()
                .checkoutGroupId(checkoutId)
                .payerId(UUID.randomUUID())
                .amount(amount)
                .method(PaymentMethod.ONLINE_BANKING)
                .paymentCode(paymentCode)
                .expiredAt(Instant.now().plusSeconds(900))
                .build();
        payment.setStatus(PaymentStatus.PENDING);
        return payment;
    }

    private CheckoutGroup createCheckout(UUID id, CheckoutGroupStatus status) {
        CheckoutGroup checkout = CheckoutGroup.builder()
                .buyerId(UUID.randomUUID())
                .totalAmount(new BigDecimal("100000.00"))
                .expiredAt(Instant.now().plusSeconds(900))
                .build();
        org.springframework.test.util.ReflectionTestUtils.setField(checkout, "id", id);
        checkout.setStatus(status);
        checkout.setExpiredAt(Instant.now().plusSeconds(900));
        checkout.setTotalAmount(new BigDecimal("100000.00"));
        return checkout;
    }
}
