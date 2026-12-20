package com.moldy.moldymarket.payment.observability;

import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe payment metrics collector tracking webhook throughput, authentication failures,
 * processing latency, matching outcomes, retries, reconciliation recoveries, pending payments,
 * and outbox backlog without exposing sensitive credentials.
 */
@Component
public class PaymentMetrics {

    private final LongAdder webhookReceived = new LongAdder();
    private final LongAdder webhookAuthFailed = new LongAdder();
    private final LongAdder webhookLatencyCount = new LongAdder();
    private final LongAdder webhookLatencyTotalNanos = new LongAdder();
    private final AtomicLong webhookLatencyMaxNanos = new AtomicLong();
    private final LongAdder processingRetries = new LongAdder();
    private final LongAdder reconciliationRecovered = new LongAdder();
    private final LongAdder duplicateTransactions = new LongAdder();
    private final EnumMap<MatchStatus, LongAdder> matchingOutcomes = new EnumMap<>(MatchStatus.class);

    private final PaymentRepository paymentRepository;
    private final JdbcTemplate jdbcTemplate;

    public PaymentMetrics(
            ObjectProvider<PaymentRepository> paymentRepositoryProvider,
            ObjectProvider<JdbcTemplate> jdbcTemplateProvider
    ) {
        this.paymentRepository = paymentRepositoryProvider != null ? paymentRepositoryProvider.getIfAvailable() : null;
        this.jdbcTemplate = jdbcTemplateProvider != null ? jdbcTemplateProvider.getIfAvailable() : null;
        for (MatchStatus status : MatchStatus.values()) {
            matchingOutcomes.put(status, new LongAdder());
        }
    }

    public static PaymentMetrics noop() {
        return new PaymentMetrics(null, null);
    }

    public void recordWebhookReceived() {
        webhookReceived.increment();
    }

    public void recordWebhookAuthFailed() {
        webhookAuthFailed.increment();
    }

    public void recordWebhookLatency(long durationNanos) {
        long clamped = Math.max(durationNanos, 0L);
        webhookLatencyCount.increment();
        webhookLatencyTotalNanos.add(clamped);
        webhookLatencyMaxNanos.accumulateAndGet(clamped, Math::max);
    }

    public void recordMatchingOutcome(MatchStatus outcome) {
        if (outcome != null) {
            matchingOutcomes.get(outcome).increment();
        }
    }

    public void recordProcessingRetry() {
        processingRetries.increment();
    }

    public void recordReconciliationRecovered() {
        reconciliationRecovered.increment();
    }

    public void recordDuplicateTransaction() {
        duplicateTransactions.increment();
    }

    public long getWebhookReceivedCount() {
        return webhookReceived.sum();
    }

    public long getWebhookAuthFailedCount() {
        return webhookAuthFailed.sum();
    }

    public long getWebhookLatencyCount() {
        return webhookLatencyCount.sum();
    }

    public long getWebhookLatencyTotalNanos() {
        return webhookLatencyTotalNanos.sum();
    }

    public long getWebhookLatencyMaxNanos() {
        return webhookLatencyMaxNanos.get();
    }

    public long getMatchingOutcomeCount(MatchStatus status) {
        return status != null ? matchingOutcomes.get(status).sum() : 0L;
    }

    public long getProcessingRetryCount() {
        return processingRetries.sum();
    }

    public long getReconciliationRecoveredCount() {
        return reconciliationRecovered.sum();
    }

    public long getDuplicateTransactionCount() {
        return duplicateTransactions.sum();
    }

    public long getPendingPaymentCount() {
        if (paymentRepository == null) {
            return 0L;
        }
        try {
            return paymentRepository.countByMethodAndStatus(PaymentMethod.ONLINE_BANKING, PaymentStatus.PENDING);
        } catch (Exception ex) {
            return 0L;
        }
    }

    public long getOutboxBacklog() {
        if (jdbcTemplate == null) {
            return 0L;
        }
        try {
            Long count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM payment_outbox_events WHERE status IN ('PENDING', 'PROCESSING')",
                    Long.class
            );
            return count != null ? count : 0L;
        } catch (Exception ex) {
            return 0L;
        }
    }

    public Snapshot snapshot() {
        EnumMap<MatchStatus, Long> outcomes = new EnumMap<>(MatchStatus.class);
        for (Map.Entry<MatchStatus, LongAdder> entry : matchingOutcomes.entrySet()) {
            outcomes.put(entry.getKey(), entry.getValue().sum());
        }
        return new Snapshot(
                getWebhookReceivedCount(),
                getWebhookAuthFailedCount(),
                getWebhookLatencyCount(),
                getWebhookLatencyTotalNanos(),
                getWebhookLatencyMaxNanos(),
                Map.copyOf(outcomes),
                getProcessingRetryCount(),
                getReconciliationRecoveredCount(),
                getDuplicateTransactionCount(),
                getPendingPaymentCount(),
                getOutboxBacklog()
        );
    }

    public record Snapshot(
            long webhookReceivedCount,
            long webhookAuthFailureCount,
            long webhookLatencySamples,
            long webhookLatencyTotalNanos,
            long webhookLatencyMaxNanos,
            Map<MatchStatus, Long> matchingOutcomeCounts,
            long processingRetryCount,
            long reconciliationRecoveryCount,
            long duplicateTransactionCount,
            long pendingPaymentCount,
            long outboxBacklog
    ) {
    }
}
