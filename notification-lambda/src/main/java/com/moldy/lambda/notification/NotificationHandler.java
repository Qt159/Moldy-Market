package com.moldy.lambda.notification;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.moldy.shared.notification.NotificationEvent;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.util.ArrayList;
import java.util.List;

public class NotificationHandler
        implements RequestHandler<SQSEvent, SQSBatchResponse> {

    private final ObjectMapper objectMapper;
    private final DynamoDbService dynamoDbService;
    private final BrevoEmailService emailService;

    public NotificationHandler() {
        this.objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        Region region = Region.of(
                System.getenv().getOrDefault("AWS_REGION", "ap-south-1"));

        DefaultCredentialsProvider credentials =
                DefaultCredentialsProvider.create();

        DynamoDbClient dynamoDbClient = DynamoDbClient.builder()
                .region(region)
                .credentialsProvider(credentials)
                .build();

        this.dynamoDbService = new DynamoDbService(dynamoDbClient, requireEnvironmentVariable("DYNAMODB_TABLE_NAME"));
        this.emailService = new BrevoEmailService(objectMapper,
                System.getenv("BREVO_API_KEY"),
                System.getenv("BREVO_SENDER_EMAIL"),
                System.getenv().getOrDefault("BREVO_SENDER_NAME", "Moldy Market"));
    }

    NotificationHandler(
            ObjectMapper objectMapper,
            DynamoDbService dynamoDbService,
            BrevoEmailService emailService) {
        this.objectMapper = objectMapper;
        this.dynamoDbService = dynamoDbService;
        this.emailService = emailService;
    }

    @Override
    public SQSBatchResponse handleRequest(SQSEvent event, Context context) {
        List<SQSBatchResponse.BatchItemFailure> failures = new ArrayList<>();

        for (SQSEvent.SQSMessage message : event.getRecords()) {
            try {
                NotificationEvent notification =
                        parseEvent(message, context);

                if (notification == null) {
                    // Let the SQS redrive policy move malformed messages to the DLQ.
                    addFailure(failures, message);
                    continue;
                }

                dynamoDbService.saveNotificationIfAbsent(notification);

                if (shouldSendEmail(notification)) {
                    processEmail(notification, context);
                }

                safeLog(context, String.format(
                        "[OK] messageId=%s notificationId=%s type=%s%n",
                        message.getMessageId(),
                        notification.notificationId(),
                        notification.type()
                ));

            } catch (RetryableException e) {
                logError(context, "RETRYABLE", message, e);
                addFailure(failures, message);

            } catch (Exception e) {
                logError(context, "ERROR", message, e);
                addFailure(failures, message);
            }
        }

        return SQSBatchResponse.builder()
                .withBatchItemFailures(failures)
                .build();
    }

    private void processEmail(NotificationEvent event, Context context) {
        processDelivery(event, "EMAIL", () -> emailService.sendEmail(event), context);
    }

    private void processDelivery(NotificationEvent event, String channel, Runnable send, Context context) {
        String claimToken = dynamoDbService.claimDelivery(event, channel);

        if (claimToken == null) {
            // Đang được xử lý hoặc đã gửi thành công.
            return;
        }

        try {
            send.run();
            dynamoDbService.markDeliverySent(event, channel, claimToken);

        } catch (PermanentDeliveryException e) {
            dynamoDbService.markDeliveryPermanentlyFailed(event, channel, claimToken, safeDeliveryError(e));
            safeLog(context, String.format(
                    "[PERMANENT] message notificationId=%s channel=%s status=%d%n",
                    event.notificationId(), channel, e.statusCode()));

        } catch (RuntimeException e) {
            dynamoDbService.markDeliveryFailed(event, channel, claimToken, safeDeliveryError(e));
            throw e;
        }
    }

    private NotificationEvent parseEvent(SQSEvent.SQSMessage message, Context context) {
        try {
            JsonNode payload = objectMapper.readTree(message.getBody());
            NotificationEvent notification;
            if (payload.hasNonNull("schemaVersion")) {
                validateVersionedPayloadShape(payload);
                notification = objectMapper.treeToValue(payload, NotificationEvent.class);
            } else {
                notification = readLegacyEvent(payload);
            }

            validateEvent(notification);
            return notification;

        } catch (Exception e) {
            safeLog(context, String.format(
                    "[INVALID] messageId=%s reason=malformed or invalid notification event%n",
                    message.getMessageId()
            ));

            return null;
        }
    }

    private void validateVersionedPayloadShape(JsonNode payload) {
        JsonNode schemaVersion = payload.get("schemaVersion");
        if (schemaVersion == null || !schemaVersion.isIntegralNumber() || schemaVersion.intValue() != 1) {
            throw new IllegalArgumentException("Unsupported notification schemaVersion");
        }
        String[] requiredTextFields = {
                "eventId", "eventType", "notificationId", "aggregateType", "aggregateId",
                "userId", "type", "title", "content", "createdAt"
        };
        for (String field : requiredTextFields) {
            JsonNode value = payload.get(field);
            if (value == null || !value.isTextual() || value.asText().isBlank()) {
                throw new IllegalArgumentException("Missing required notification field: " + field);
            }
        }
        JsonNode emailDeliveryEnabled = payload.get("emailDeliveryEnabled");
        if (emailDeliveryEnabled == null || !emailDeliveryEnabled.isBoolean()) {
            throw new IllegalArgumentException("Missing required notification field: emailDeliveryEnabled");
        }
    }

    private NotificationEvent readLegacyEvent(JsonNode payload) throws Exception {
        String notificationId = text(payload, "notificationId");
        String userId = text(payload, "userId");
        String type = text(payload, "type");
        com.moldy.shared.notification.NotificationType notificationType =
                com.moldy.shared.notification.NotificationType.valueOf(type);
        String recipientEmail = text(payload, "recipientEmail");
        boolean emailEnabled = recipientEmail != null && !recipientEmail.isBlank() && switch (notificationType) {
            case PAYMENT_SUCCESS, PAYMENT_SUCCEEDED, PAYMENT_FAILED, ORDER_COMPLETED,
                    ESCROW_RELEASED, ESCROW_REFUNDED, DISPUTE_OPENED, DISPUTE_RESOLVED,
                    WITHDRAWAL_STATUS_CHANGED, WITHDRAWAL_SUCCESS, WITHDRAWAL_FAILED -> true;
            default -> false;
        };
        String referenceType = text(payload, "referenceType");
        String referenceId = text(payload, "referenceId");
        return new NotificationEvent(1, notificationId, type, notificationId,
                referenceType == null ? "NOTIFICATION" : referenceType,
                referenceId == null ? notificationId : referenceId,
                userId, notificationType, referenceType, referenceId,
                text(payload, "title"), text(payload, "content"),
                objectMapper.treeToValue(payload.get("createdAt"), java.time.Instant.class),
                recipientEmail, emailEnabled);
    }

    private String text(JsonNode payload, String name) {
        JsonNode value = payload.get(name);
        return value == null || value.isNull() ? null : value.asText();
    }

    private void validateEvent(NotificationEvent event) {
        if (event == null
                || event.notificationId() == null
                || event.eventId() == null
                || event.schemaVersion() != 1
                || event.eventType() == null
                || event.aggregateType() == null
                || event.aggregateId() == null
                || event.userId() == null
                || event.type() == null
                || event.title() == null
                || event.content() == null
                || event.createdAt() == null) {
            throw new IllegalArgumentException(
                    "Notification event contains missing required fields"
            );
        }
        java.util.UUID.fromString(event.eventId());
        java.util.UUID.fromString(event.notificationId());
        java.util.UUID.fromString(event.userId());
        if (event.emailDeliveryEnabled() && (event.recipientEmail() == null || event.recipientEmail().isBlank()))
            throw new IllegalArgumentException("Email delivery requires recipientEmail");
    }

    private boolean shouldSendEmail(NotificationEvent event) {
        return event.emailDeliveryEnabled();
    }

    private String safeDeliveryError(RuntimeException exception) {
        if (exception instanceof PermanentDeliveryException permanent && permanent.statusCode() > 0)
            return exception.getClass().getSimpleName() + " HTTP " + permanent.statusCode();
        return exception.getClass().getSimpleName();
    }

    private static String requireEnvironmentVariable(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable " + name + " is required");
        }
        return value;
    }

    private void addFailure(
            List<SQSBatchResponse.BatchItemFailure> failures,
            SQSEvent.SQSMessage message
    ) {
        failures.add(
                SQSBatchResponse.BatchItemFailure.builder()
                        .withItemIdentifier(message.getMessageId())
                        .build()
        );
    }

    private void logError(
            Context context,
            String level,
            SQSEvent.SQSMessage message,
            Exception e
    ) {
        safeLog(context, String.format(
                "[%s] messageId=%s errorType=%s%n",
                level,
                message.getMessageId(),
                e.getClass().getSimpleName()
        ));
    }

    private void safeLog(Context context, String message) {
        if (context != null && context.getLogger() != null) {
            context.getLogger().log(message);
        }
    }
}
