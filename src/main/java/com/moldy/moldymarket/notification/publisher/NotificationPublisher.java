package com.moldy.moldymarket.notification.publisher;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.moldy.shared.notification.NotificationEvent;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Sends one outbox event to the configured SQS Standard queue. */
@Component
@ConditionalOnProperty(name = "notifications.outbox.enabled", havingValue = "true")
public class NotificationPublisher {

    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper;

    public NotificationPublisher(SqsClient sqsClient, ObjectMapper objectMapper) {
        this.sqsClient = sqsClient;
        this.objectMapper = objectMapper;
    }

    @Value("${aws.sqs.notification-queue-url:}")
    private String queueUrl;

    @PostConstruct
    void requireQueueUrlWhenEnabled() {
        if (queueUrl == null || queueUrl.isBlank()) {
            throw new IllegalStateException(
                    "aws.sqs.notification-queue-url is required when notifications.outbox.enabled=true");
        }
    }

    public record BatchPublishResult(Set<Integer> successfulIndexes, Map<Integer, String> failures) {}

    public BatchPublishResult publishBatch(List<NotificationEvent> events) {
        if (events == null || events.isEmpty()) {
            return new BatchPublishResult(Set.of(), Map.of());
        }

        List<SendMessageBatchRequestEntry> entries = new ArrayList<>(events.size());
        for (int i = 0; i < events.size(); i++) {
            try {
                entries.add(SendMessageBatchRequestEntry.builder()
                        .id(String.valueOf(i))
                        .messageBody(objectMapper.writeValueAsString(events.get(i)))
                        .build());
            } catch (JacksonException exception) {
                throw new IllegalStateException("Failed to serialize notification event", exception);
            }
        }

        SendMessageBatchResponse response = sqsClient.sendMessageBatch(SendMessageBatchRequest.builder()
                .queueUrl(queueUrl)
                .entries(entries)
                .build());

        Set<Integer> successful = new HashSet<>();
        for (var success : response.successful()) {
            successful.add(Integer.parseInt(success.id()));
        }
        Map<Integer, String> failures = new HashMap<>();
        for (var failure : response.failed()) {
            failures.put(Integer.parseInt(failure.id()),
                    failure.code() + (failure.message() == null ? "" : ": " + failure.message()));
        }
        return new BatchPublishResult(successful, failures);
    }

    public void publish(NotificationEvent event) {
        try {
            String messageBody = objectMapper.writeValueAsString(event);
            sqsClient.sendMessage(
                    SendMessageRequest.builder()
                            .queueUrl(queueUrl)
                            .messageBody(messageBody)
                            .build());

        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "Failed to serialize notification event",
                    exception);
        }
    }
}
