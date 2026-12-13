package com.moldy.moldymarket.payment.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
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
import com.moldy.moldymarket.payment.observability.PaymentLogEvents;
import com.moldy.moldymarket.payment.observability.PaymentMetrics;
import com.moldy.moldymarket.payment.outbox.PaymentOutboxRepository;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.payment.repository.PaymentTransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Core payment processing: runs in its own transaction (REQUIRES_NEW) to atomically:
 *   1. Lock and match the incoming transfer against a pending Payment.
 *   2. Transition Payment → SUCCESSFUL.
 *   3. Confirm checkout, orders, vouchers and cart (via CheckoutPaymentService).
 *   4. Insert a durable PAYMENT_SUCCEEDED outbox event for notification delivery.
 *
 * All four steps commit together or roll back together, eliminating the split-brain
 * risk of Payment=SUCCESSFUL without a confirmed Checkout.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentProcessingService {

    private final PaymentTransactionRepository paymentTransactionRepository;
    private final PaymentRepository paymentRepository;
    private final CheckoutGroupRepository checkoutGroupRepository;
    private final CheckoutExpirationService checkoutExpirationService;
    private final CheckoutPaymentService checkoutPaymentService;
    private final PaymentOutboxRepository paymentOutboxRepository;
    private final SePayProperties sePayProperties;
    private final PaymentMetrics paymentMetrics;

    public record ProcessingOutcome(
            MatchStatus matchStatus,
            UUID checkoutGroupId,
            UUID paymentId,
            boolean alreadyProcessed
    ) {
    }

    @Transactional(propagation = Propagation.REQUIRED, timeout = 20)
    public ProcessingOutcome processTransaction(UUID transactionId) {
        PaymentTransaction tx = paymentTransactionRepository.findByIdForUpdate(transactionId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND, "Payment transaction not found"));

        if (tx.isProcessed()) {
            UUID checkoutGroupId = null;
            if (tx.getResolvedPaymentId() != null) {
                checkoutGroupId = paymentRepository.findById(tx.getResolvedPaymentId())
                        .map(Payment::getCheckoutGroupId)
                        .orElse(null);
            }
            return new ProcessingOutcome(tx.getMatchStatus(), checkoutGroupId, tx.getResolvedPaymentId(), true);
        }

        if (tx.getTransferType() == TransferType.OUT) {
            tx.recordOutcome(null, MatchStatus.IGNORED, false, "Outgoing bank transfer ignored", null);
            paymentMetrics.recordMatchingOutcome(MatchStatus.IGNORED);
            return new ProcessingOutcome(MatchStatus.IGNORED, null, null, false);
        }

        if ("SEPAY".equalsIgnoreCase(tx.getProvider()) && !AccountMatcher.matches(
                sePayProperties.getBank().getAccount(),
                sePayProperties.getBank().getSubAccounts(),
                tx.getAccountNumber(),
                tx.getSubAccount()
        )) {
            tx.recordOutcome(null, MatchStatus.ACCOUNT_MISMATCH, true, "Receiving bank account mismatch", null);
            paymentMetrics.recordMatchingOutcome(MatchStatus.ACCOUNT_MISMATCH);
            log.warn("event={} provider={} externalId={} accountMatches=false",
                    PaymentLogEvents.PAYMENT_ACCOUNT_MISMATCH, tx.getProvider(), tx.getExternalId());
            return new ProcessingOutcome(MatchStatus.ACCOUNT_MISMATCH, null, null, false);
        }

        PaymentReferenceParser.ParseResult parsedRef =
                PaymentReferenceParser.parse(tx.getPaymentCode(), tx.getContent(), tx.getDescription());
        if (!parsedRef.hasValidReference()) {
            MatchStatus status = parsedRef.status() == PaymentReferenceParser.Status.INVALID
                    ? MatchStatus.INVALID_REFERENCE
                    : MatchStatus.UNMATCHED;
            String reason = status == MatchStatus.INVALID_REFERENCE
                    ? "Malformed payment reference format"
                    : "No payment reference found in transfer";
            tx.recordOutcome(parsedRef.reference(), status, true, reason, null);
            paymentMetrics.recordMatchingOutcome(status);
            log.warn("event={} matchStatus={} provider={} externalId={} code={}",
                    PaymentLogEvents.PAYMENT_UNMATCHED, status, tx.getProvider(), tx.getExternalId(), parsedRef.reference());
            return new ProcessingOutcome(status, null, null, false);
        }

        String code = parsedRef.reference();
        UUID checkoutId = paymentRepository.findCheckoutGroupIdByPaymentCode(code).orElse(null);
        if (checkoutId == null) {
            tx.recordOutcome(code, MatchStatus.UNMATCHED, true, "No payment found matching code " + code, null);
            paymentMetrics.recordMatchingOutcome(MatchStatus.UNMATCHED);
            log.warn("event={} matchStatus=UNMATCHED provider={} externalId={} code={} amount={}",
                    PaymentLogEvents.PAYMENT_UNMATCHED, tx.getProvider(), tx.getExternalId(), code, tx.getTransferAmount());
            return new ProcessingOutcome(MatchStatus.UNMATCHED, null, null, false);
        }

        // Consistent lock ordering: checkout_group before payment
        CheckoutGroup checkout = checkoutGroupRepository.findByIdForUpdate(checkoutId)
                .orElseThrow(() -> new AppException(ErrorCode.CHECKOUT_GROUP_NOT_EXISTED));
        Payment payment = paymentRepository.findByCheckoutGroupIdForUpdate(checkoutId)
                .orElseThrow(() -> new AppException(ErrorCode.PAYMENT_NOT_EXISTED));

        return applyVerifiedTransferToLockedPayment(tx, code, checkout, payment);
    }

    /**
     * Shared matching and state-transition core used by both webhook processing and
     * manual {@link PaymentService#markPaid} verification. Caller must hold pessimistic locks
     * on {@code checkout} and {@code payment} and an active transaction.
     */
    public ProcessingOutcome applyVerifiedTransferToLockedPayment(
            PaymentTransaction tx,
            String code,
            CheckoutGroup checkout,
            Payment payment
    ) {
        UUID checkoutId = checkout.getId();

        if (payment.getMethod() != PaymentMethod.ONLINE_BANKING) {
            tx.recordOutcome(code, MatchStatus.UNMATCHED, true, "Payment method is not ONLINE_BANKING", payment.getId());
            paymentMetrics.recordMatchingOutcome(MatchStatus.UNMATCHED);
            log.warn("event={} matchStatus=UNMATCHED paymentId={} method={} externalId={}",
                    PaymentLogEvents.PAYMENT_UNMATCHED, payment.getId(), payment.getMethod(), tx.getExternalId());
            return new ProcessingOutcome(MatchStatus.UNMATCHED, checkoutId, payment.getId(), false);
        }

        if (tx.getTransferAmount() == null || payment.getAmount().compareTo(tx.getTransferAmount()) != 0) {
            String reason = "Expected amount " + payment.getAmount() + " but received " + tx.getTransferAmount();
            tx.recordOutcome(code, MatchStatus.AMOUNT_MISMATCH, true, reason, payment.getId());
            paymentMetrics.recordMatchingOutcome(MatchStatus.AMOUNT_MISMATCH);
            log.warn("event={} paymentId={} expected={} received={} externalId={}",
                    PaymentLogEvents.PAYMENT_AMOUNT_MISMATCH, payment.getId(), payment.getAmount(),
                    tx.getTransferAmount(), tx.getExternalId());
            return new ProcessingOutcome(MatchStatus.AMOUNT_MISMATCH, checkoutId, payment.getId(), false);
        }

        Instant now = Instant.now();

        if (payment.getStatus() == PaymentStatus.SUCCESSFUL) {
            if (payment.getPaymentTransaction() != null
                    && payment.getPaymentTransaction().getId().equals(tx.getId())) {
                // Same transaction re-delivered: idempotent re-enqueue
                tx.recordOutcome(code, MatchStatus.MATCHED, false, null, payment.getId());
                enqueuePaymentSucceeded(checkoutId, payment);
                return new ProcessingOutcome(MatchStatus.MATCHED, checkoutId, payment.getId(), true);
            }
            tx.recordOutcome(code, MatchStatus.DUPLICATE, true,
                    "Payment already SUCCESSFUL with another transaction", payment.getId());
            paymentMetrics.recordMatchingOutcome(MatchStatus.DUPLICATE);
            paymentMetrics.recordDuplicateTransaction();
            log.info("event={} paymentId={} paymentStatus={} externalId={}",
                    PaymentLogEvents.PAYMENT_DUPLICATE, payment.getId(), payment.getStatus(), tx.getExternalId());
            return new ProcessingOutcome(MatchStatus.DUPLICATE, checkoutId, payment.getId(), false);
        }

        if (payment.getStatus() != PaymentStatus.PENDING) {
            tx.recordOutcome(code, MatchStatus.LATE, true,
                    "Payment already in status " + payment.getStatus(), payment.getId());
            paymentMetrics.recordMatchingOutcome(MatchStatus.LATE);
            log.warn("event={} matchStatus=LATE paymentId={} paymentStatus={} externalId={}",
                    PaymentLogEvents.PAYMENT_UNMATCHED, payment.getId(), payment.getStatus(), tx.getExternalId());
            return new ProcessingOutcome(MatchStatus.LATE, checkoutId, payment.getId(), false);
        }

        if (checkout.getStatus() != CheckoutGroupStatus.PENDING_PAYMENT
                || checkout.getExpiredAt() == null
                || !now.isBefore(checkout.getExpiredAt())) {
            checkoutExpirationService.expire(checkoutId, now);
            tx.recordOutcome(code, MatchStatus.LATE, true,
                    "Checkout expired or invalid status " + checkout.getStatus(), payment.getId());
            paymentMetrics.recordMatchingOutcome(MatchStatus.LATE);
            log.warn("event={} matchStatus=LATE checkoutId={} checkoutStatus={} expiredAt={} externalId={}",
                    PaymentLogEvents.PAYMENT_UNMATCHED, checkoutId, checkout.getStatus(),
                    checkout.getExpiredAt(), tx.getExternalId());
            return new ProcessingOutcome(MatchStatus.LATE, checkoutId, payment.getId(), false);
        }

        // ── Core atomic business operation ───────────────────────────────────────
        // All four mutations below commit together or roll back together.
        payment.confirmPaid(tx, now);
        tx.recordOutcome(code, MatchStatus.MATCHED, false, null, payment.getId());

        // Confirm checkout, orders, vouchers, cart — MANDATORY means same transaction
        checkoutPaymentService.confirmOnline(checkoutId);

        // Durable outbox event for notification delivery
        enqueuePaymentSucceeded(checkoutId, payment);
        // ─────────────────────────────────────────────────────────────────────────

        paymentMetrics.recordMatchingOutcome(MatchStatus.MATCHED);
        log.info("event={} paymentId={} checkoutId={} code={} amount={} externalId={}",
                PaymentLogEvents.PAYMENT_MATCHED, payment.getId(), checkoutId, code,
                payment.getAmount(), tx.getExternalId());
        log.info("event={} paymentId={} checkoutId={} externalId={}",
                PaymentLogEvents.PAYMENT_SUCCESSFUL, payment.getId(), checkoutId, tx.getExternalId());

        return new ProcessingOutcome(MatchStatus.MATCHED, checkoutId, payment.getId(), false);
    }

    private void enqueuePaymentSucceeded(UUID checkoutId, Payment payment) {
        String key = "PAYMENT_SUCCEEDED:" + checkoutId;
        UUID paymentId = payment.getId();
        String payload = "{\"checkoutGroupId\":\"" + checkoutId
                + "\",\"paymentId\":\"" + paymentId
                + "\",\"payerId\":\"" + payment.getPayerId()
                + "\",\"amount\":\"" + payment.getAmount()
                + "\",\"paidAt\":\"" + payment.getPaidAt() + "\"}";
        paymentOutboxRepository.enqueue(key, EventType.PAYMENT_SUCCEEDED, checkoutId, payload);
    }
}
