package com.moldy.shared.notification;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Versioned SQS contract. Contains presentation data only, never persistence entities. */
public record NotificationEvent(
        int schemaVersion,
        String eventId,
        String eventType,
        String notificationId,
        String aggregateType,
        String aggregateId,
        String userId,
        NotificationType type,
        String referenceType,
        String referenceId,
        String title,
        String content,
        Instant createdAt,
        String recipientEmail,
        boolean emailDeliveryEnabled
) {
    public NotificationEvent {
        if (schemaVersion != 1) throw new IllegalArgumentException("Unsupported notification schemaVersion");
        requireText(eventId, "eventId");
        requireText(eventType, "eventType");
        requireText(notificationId, "notificationId");
        requireText(aggregateType, "aggregateType");
        requireText(aggregateId, "aggregateId");
        requireText(userId, "userId");
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        requireText(title, "title");
        requireText(content, "content");
        if (emailDeliveryEnabled && (recipientEmail == null || recipientEmail.isBlank())) {
            throw new IllegalArgumentException("recipientEmail is required for email delivery");
        }
        UUID.fromString(eventId);
        UUID.fromString(notificationId);
        UUID.fromString(userId);
        if (emailDeliveryEnabled && !recipientEmail.contains("@")) {
            throw new IllegalArgumentException("recipientEmail is invalid");
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " must not be blank");
    }

    public NotificationEvent withRecipientEmail(String email) {
        return new NotificationEvent(schemaVersion, eventId, eventType, notificationId,
                aggregateType, aggregateId, userId, type, referenceType, referenceId,
                title, content, createdAt, email, emailDeliveryEnabled && email != null && !email.isBlank());
    }
}
