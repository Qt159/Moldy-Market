package com.moldy.moldymarket.notification.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "notifications", indexes = {
        @Index(name = "idx_notifications_user_created", columnList = "user_id, created_at, id"),
        @Index(name = "idx_notifications_user_read", columnList = "user_id, is_read")
})
public class NotificationEntity {
    @Id
    private UUID id;
    @Column(name = "user_id", nullable = false)
    private UUID userId;
    @Column(nullable = false, length = 80)
    private String type;
    @Column(nullable = false, length = 200)
    private String title;
    @Column(nullable = false, columnDefinition = "text")
    private String content;
    @Column(name = "reference_type", length = 80)
    private String referenceType;
    @Column(name = "reference_id")
    private String referenceId;
    @Column(name = "is_read", nullable = false)
    private boolean read;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "read_at")
    private Instant readAt;
    @Column(name = "deleted_at")
    private Instant deletedAt;

    protected NotificationEntity() {}

    public NotificationEntity(UUID id, UUID userId, String type, String title, String content,
            String referenceType, String referenceId, Instant createdAt) {
        this.id = id;
        this.userId = userId;
        this.type = type;
        this.title = title;
        this.content = content;
        this.referenceType = referenceType;
        this.referenceId = referenceId;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public String getType() { return type; }
    public String getTitle() { return title; }
    public String getContent() { return content; }
    public String getReferenceType() { return referenceType; }
    public String getReferenceId() { return referenceId; }
    public boolean isRead() { return read; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getReadAt() { return readAt; }
    public Instant getDeletedAt() { return deletedAt; }
    public void markRead(Instant now) { if (!read) { read = true; readAt = now; } }
    public void markUnread() { read = false; readAt = null; }
    public void softDelete(Instant now) { deletedAt = now; }
    public void restore() { deletedAt = null; }
}
