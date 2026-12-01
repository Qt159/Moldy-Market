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
