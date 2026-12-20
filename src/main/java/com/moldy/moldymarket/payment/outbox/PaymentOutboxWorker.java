package com.moldy.moldymarket.payment.outbox;

import com.moldy.moldymarket.payment.entity.PaymentOutboxEvent.EventType;
import com.moldy.moldymarket.payment.observability.PaymentLogEvents;
import com.moldy.moldymarket.payment.observability.PaymentMetrics;
import com.moldy.moldymarket.payment.outbox.PaymentOutboxRepository.ClaimedPaymentOutboxEvent;
import com.moldy.moldymarket.payment.event.PaymentCompletedEvent;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Scheduled worker that completes durable PAYMENT_SUCCEEDED notification outbox events. */
@Slf4j
@Component
public class PaymentOutboxWorker {

    private final PaymentOutboxRepository outboxRepository;
    private final PaymentMetrics paymentMetrics;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final int batchSize;
    private final int maxRetries;
    private final Duration initialDelay;
    private final Duration maxDelay;
    private final Duration claimLease;

    private record PaymentSucceededPayload(UUID checkoutGroupId, UUID paymentId, UUID payerId,
                                           BigDecimal amount, Instant paidAt) {}

    public PaymentOutboxWorker(
            PaymentOutboxRepository outboxRepository,
            PaymentMetrics paymentMetrics,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper,
            @Value("${payment.outbox.batch-size:20}") int batchSize,
            @Value("${payment.outbox.max-retries:12}") int maxRetries,
            @Value("${payment.outbox.initial-retry-delay:5s}") Duration initialDelay,
            @Value("${payment.outbox.max-retry-delay:1h}") Duration maxDelay,
            @Value("${payment.outbox.claim-lease:2m}") Duration claimLease
    ) {
        if (batchSize < 1 || batchSize > 100 || maxRetries < 1
                || initialDelay.isNegative() || initialDelay.isZero()
                || maxDelay.compareTo(initialDelay) < 0
                || claimLease.isNegative() || claimLease.isZero()) {
            throw new IllegalArgumentException("Invalid payment outbox configuration");
        }
        this.outboxRepository = outboxRepository;
        this.paymentMetrics = paymentMetrics != null ? paymentMetrics : PaymentMetrics.noop();
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
        this.initialDelay = initialDelay;
        this.maxDelay = maxDelay;
        this.claimLease = claimLease;
    }

    @Scheduled(fixedDelayString = "${payment.outbox.interval:5s}")
    public void processPendingEvents() {
        UUID claimToken = UUID.randomUUID();
        List<ClaimedPaymentOutboxEvent> batch = outboxRepository.claimBatch(batchSize, claimLease, claimToken);
        batch.forEach(this::executeAndHandleFailure);
    }

    private void executeAndHandleFailure(ClaimedPaymentOutboxEvent event) {
        try {
            if (event.eventType() == EventType.PAYMENT_SUCCEEDED) {
                PaymentSucceededPayload payload = objectMapper.readValue(event.payload(), PaymentSucceededPayload.class);
                if (payload != null) {
                    eventPublisher.publishEvent(new PaymentCompletedEvent(payload.paymentId(), payload.checkoutGroupId(),
                            payload.payerId(), payload.amount(), payload.paidAt()));
                }
                outboxRepository.markCompleted(event.id(), event.claimToken());
                return;
            }
            outboxRepository.markCompleted(event.id(), event.claimToken());
        } catch (Exception ex) {
            Duration delay = retryDelay(event.retryCount());
            boolean updated = outboxRepository.recordFailure(
                    event.id(),
                    event.claimToken(),
                    maxRetries,
                    delay,
                    ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName()
            );
            paymentMetrics.recordProcessingRetry();
            if (updated && event.retryCount() + 1 < maxRetries) {
                log.warn("event={} outboxId={} eventType={} aggregateId={} retryCount={} nextRetrySeconds={} error={}",
                        PaymentLogEvents.PAYMENT_PROCESSING_FAILED, event.id(), event.eventType(),
                        event.aggregateId(), event.retryCount() + 1, delay.toSeconds(), ex.getMessage());
            } else {
                log.error("event={} status=DEAD_LETTER outboxId={} eventType={} aggregateId={} retries={} error={}",
                        PaymentLogEvents.PAYMENT_PROCESSING_FAILED, event.id(), event.eventType(),
                        event.aggregateId(), event.retryCount() + 1, ex.getMessage());
            }
        }
    }

    Duration retryDelay(int retryCount) {
        int exponent = Math.min(Math.max(retryCount, 0), 30);
        long multiplier = 1L << exponent;
        try {
            Duration backoff = initialDelay.multipliedBy(multiplier);
            return backoff.compareTo(maxDelay) > 0 ? maxDelay : backoff;
        } catch (ArithmeticException overflow) {
            return maxDelay;
        }
    }
}
