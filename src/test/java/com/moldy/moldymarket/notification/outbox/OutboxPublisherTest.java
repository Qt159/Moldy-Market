package com.moldy.moldymarket.notification.outbox;

import com.moldy.moldymarket.notification.publisher.NotificationPublisher;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxPublisherTest {
    private final OutboxRepository repository = mock(OutboxRepository.class);
    private final NotificationPublisher publisher = mock(NotificationPublisher.class);
    private final ObjectMapper mapper = new ObjectMapper();

    private OutboxPublisher create() {
        return new OutboxPublisher(repository, publisher, mapper, 10, 3,
                Duration.ofSeconds(5), Duration.ofMinutes(1), Duration.ofMinutes(2));
    }

    @Test void marksSuccessfulPublishUsingClaimToken() {
        UUID id = UUID.randomUUID(), token = UUID.randomUUID();
        var row = new ClaimedOutboxEvent(id, UUID.randomUUID().toString(),
                "{\"schemaVersion\":1,\"eventId\":\"33333333-3333-3333-3333-333333333333\",\"eventType\":\"OrderCreated\",\"notificationId\":\"11111111-1111-1111-1111-111111111111\",\"aggregateType\":\"ORDER\",\"aggregateId\":\"44444444-4444-4444-4444-444444444444\",\"userId\":\"22222222-2222-2222-2222-222222222222\",\"type\":\"ORDER_CREATED\",\"title\":\"Order\",\"content\":\"Created\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"emailDeliveryEnabled\":false}",
                0, token);
        when(repository.claimBatch(eq(10), eq(Duration.ofMinutes(2)), any())).thenReturn(List.of(row));
        when(repository.markPublished(id, token)).thenReturn(true);

        create().publishAvailable();

        verify(publisher).publish(any());
        verify(repository).markPublished(id, token);
    }

    @Test void schedulesBoundedRetryWhenSqsPublishFails() {
        UUID id = UUID.randomUUID(), token = UUID.randomUUID();
        var row = new ClaimedOutboxEvent(id, UUID.randomUUID().toString(),
                "{\"schemaVersion\":1,\"eventId\":\"33333333-3333-3333-3333-333333333333\",\"eventType\":\"OrderCreated\",\"notificationId\":\"11111111-1111-1111-1111-111111111111\",\"aggregateType\":\"ORDER\",\"aggregateId\":\"44444444-4444-4444-4444-444444444444\",\"userId\":\"22222222-2222-2222-2222-222222222222\",\"type\":\"ORDER_CREATED\",\"title\":\"Order\",\"content\":\"Created\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"emailDeliveryEnabled\":false}",
                0, token);
        when(repository.claimBatch(eq(10), eq(Duration.ofMinutes(2)), any())).thenReturn(List.of(row));
        doThrow(new IllegalStateException("SQS unavailable")).when(publisher).publish(any());
        when(repository.recordFailure(id, token, 3, Duration.ofSeconds(5), "IllegalStateException"))
                .thenReturn(true);

        create().publishAvailable();

        verify(repository).recordFailure(id, token, 3, Duration.ofSeconds(5), "IllegalStateException");
    }

    @Test void exhaustsAttemptsAtConfiguredLimit() {
        UUID id = UUID.randomUUID(), token = UUID.randomUUID();
        var row = new ClaimedOutboxEvent(id, UUID.randomUUID().toString(),
                "{\"schemaVersion\":1,\"eventId\":\"33333333-3333-3333-3333-333333333333\",\"eventType\":\"OrderCreated\",\"notificationId\":\"11111111-1111-1111-1111-111111111111\",\"aggregateType\":\"ORDER\",\"aggregateId\":\"44444444-4444-4444-4444-444444444444\",\"userId\":\"22222222-2222-2222-2222-222222222222\",\"type\":\"ORDER_CREATED\",\"title\":\"Order\",\"content\":\"Created\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"emailDeliveryEnabled\":false}",
                2, token);
        when(repository.claimBatch(eq(10), eq(Duration.ofMinutes(2)), any())).thenReturn(List.of(row));
        doThrow(new IllegalStateException("SQS unavailable")).when(publisher).publish(any());
        when(repository.recordFailure(id, token, 3, Duration.ofSeconds(20), "IllegalStateException"))
                .thenReturn(true);

        create().publishAvailable();

        verify(repository).recordFailure(id, token, 3, Duration.ofSeconds(20), "IllegalStateException");
    }

    @Test void invalidPayloadIsRecordedAsAFailedPublishAttempt() {
        UUID id = UUID.randomUUID(), token = UUID.randomUUID();
        var row = new ClaimedOutboxEvent(id, UUID.randomUUID().toString(), "not-json", 0, token);
        when(repository.claimBatch(eq(10), eq(Duration.ofMinutes(2)), any())).thenReturn(List.of(row));
        when(repository.recordFailure(eq(id), eq(token), eq(3), eq(Duration.ofSeconds(5)), any()))
                .thenReturn(true);

        create().publishAvailable();

        verify(repository).recordFailure(eq(id), eq(token), eq(3), eq(Duration.ofSeconds(5)), any());
    }
}
