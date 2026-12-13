package com.moldy.moldymarket.notification.outbox;

import tools.jackson.databind.ObjectMapper;
import com.moldy.moldymarket.notification.publisher.NotificationPublisher;
import com.moldy.shared.notification.NotificationEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import software.amazon.awssdk.awscore.exception.AwsServiceException;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/** Claims eligible outbox rows and publishes each event to SQS outside the claim transaction. */
@Slf4j
@ConditionalOnProperty(name = "notifications.outbox.enabled", havingValue = "true")
@Component
public class OutboxPublisher {
    private final OutboxRepository repository;
    private final NotificationPublisher publisher;
    private final ObjectMapper objectMapper;
    private final int batchSize;
    private final int maxRetries;
    private final Duration initialDelay;
    private final Duration maxDelay;
    private final Duration claimLease;

    public OutboxPublisher(
            OutboxRepository repository,
            NotificationPublisher publisher,
            ObjectMapper objectMapper,
            @Value("${outbox.publisher.batch-size:20}") int batchSize,
            @Value("${outbox.publisher.max-retries:12}") int maxRetries,
            @Value("${outbox.publisher.initial-retry-delay:5s}") Duration initialDelay,
            @Value("${outbox.publisher.max-retry-delay:1h}") Duration maxDelay,
            @Value("${outbox.publisher.claim-lease:2m}") Duration claimLease) {
        if (batchSize < 1 || batchSize > 10 || maxRetries < 1
                || initialDelay.isNegative() || initialDelay.isZero()
                || maxDelay.compareTo(initialDelay) < 0
                || claimLease.isNegative() || claimLease.isZero()) {
            throw new IllegalArgumentException("Invalid notification outbox configuration");
        }
        if (initialDelay.toSeconds() < 1 || maxDelay.toSeconds() < 1
                || claimLease.toSeconds() < 1) {
            throw new IllegalArgumentException("Outbox delays must be at least one second");
        }
        this.repository = repository;
        this.publisher = publisher;
        this.objectMapper = objectMapper;
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
        this.initialDelay = initialDelay;
        this.maxDelay = maxDelay;
        this.claimLease = claimLease;
    }

    @Scheduled(fixedDelayString = "${outbox.publisher.interval:5s}")
    public void publishAvailable() {
        UUID token = UUID.randomUUID();
        List<ClaimedOutboxEvent> claimed = repository.claimBatch(batchSize, claimLease, token);
        if (claimed.isEmpty()) return;

        java.util.LinkedHashMap<Integer, ClaimedOutboxEvent> rowsByIndex = new java.util.LinkedHashMap<>();
        java.util.ArrayList<NotificationEvent> events = new java.util.ArrayList<>();

        for (int i = 0; i < claimed.size(); i++) {
            ClaimedOutboxEvent row = claimed.get(i);
            try {
                NotificationEvent event = objectMapper.readValue(row.payload(), NotificationEvent.class);
                if (event == null) throw new IllegalStateException("Null notification event");
                rowsByIndex.put(events.size(), row);
                events.add(event);
            } catch (Exception exception) {
                recordFailure(row, exception);
            }
        }

        if (events.isEmpty()) return;

        NotificationPublisher.BatchPublishResult result;
        try {
            result = publisher.publishBatch(events);
        } catch (Exception exception) {
            for (ClaimedOutboxEvent row : rowsByIndex.values()) {
                recordFailure(row, exception);
            }
            return;
        }

        for (var entry : rowsByIndex.entrySet()) {
            int eventIndex = entry.getKey();
            ClaimedOutboxEvent row = entry.getValue();
            if (result.successfulIndexes().contains(eventIndex)) {
                markPublished(row);
            } else {
                String error = result.failures().getOrDefault(eventIndex, "SQS_BATCH_FAILURE");
                recordFailure(row, new PublishBatchException(error));
            }
        }
    }

    private static final class PublishBatchException extends RuntimeException {
        PublishBatchException(String message) {
            super(message);
        }
    }

    private void markPublished(ClaimedOutboxEvent row) {
        if (repository.markPublished(row.id(), row.claimToken())) {
            log.info("Outbox event published. outboxId={}, notificationId={}",
                    row.id(), row.notificationId());
        } else {
            log.warn("Outbox claim lost after publish. outboxId={}, notificationId={}. " +
                    "Event may be published twice, but DynamoDB idempotency will prevent duplicates.",
                    row.id(), row.notificationId());
        }
    }

    private void recordFailure(ClaimedOutboxEvent row, Exception exception) {
        Duration delay = retryDelay(row.retryCount());
        boolean updated = repository.recordFailure(row.id(), row.claimToken(), maxRetries,
                delay, safeError(exception));

        if (updated && row.retryCount() + 1 < maxRetries) {
            log.warn("Outbox publish failed, will retry. outboxId={}, notificationId={}, " +
                    "retryCount={}, nextRetryInSeconds={}",
                    row.id(), row.notificationId(), row.retryCount() + 1, delay.toSeconds());
        } else if (updated) {
            log.error("Outbox publish failed permanently after {} retries. " +
                    "Manual intervention required. outboxId={}, notificationId={}",
                    maxRetries, row.id(), row.notificationId());
        }
    }

    private Duration retryDelay(int retryCount) {
        long delay = initialDelay.toSeconds();
        long max = maxDelay.toSeconds();
        for (int i = 0; i < retryCount && delay < max; i++) {
            delay = delay > max / 2 ? max : delay * 2;
        }
        return Duration.ofSeconds(Math.min(delay, max));
    }

    private String safeError(Exception exception) {
        if (exception instanceof AwsServiceException aws && aws.awsErrorDetails() != null
                && aws.awsErrorDetails().errorCode() != null) {
            return exception.getClass().getSimpleName() + ": " + aws.awsErrorDetails().errorCode();
        }
        return exception.getClass().getSimpleName();
    }
}
