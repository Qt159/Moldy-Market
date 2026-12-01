package com.moldy.moldymarket.notification.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.notification.domain.NotificationEntity;
import com.moldy.moldymarket.notification.dto.NotificationPageResponse;
import com.moldy.moldymarket.notification.dto.NotificationRecord;
import com.moldy.moldymarket.notification.infrastructure.NotificationJpaRepository;
import com.moldy.shared.notification.NotificationEvent;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {
    private final NotificationJpaRepository repository;

    public NotificationService(NotificationJpaRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public void create(NotificationEvent event) {
        UUID id = UUID.fromString(event.notificationId());
        UUID userId = UUID.fromString(event.userId());
        String referenceId = event.referenceId();
        repository.insertIfAbsent(id, userId, event.type().name(), event.title(), event.content(),
                event.referenceType(), referenceId, event.createdAt());
    }

    @Transactional(readOnly = true)
    public NotificationPageResponse getPage(String userId, int limit, String token) {
        UUID owner = UUID.fromString(userId);
        int safeLimit = Math.min(Math.max(limit, 1), 50);
        Cursor cursor = token == null ? null : decodeCursor(owner, token);
        PageRequest page = PageRequest.of(0, safeLimit + 1);
        List<NotificationEntity> rows = cursor == null
                ? repository.findFirstPage(owner, page)
                : repository.findAfterCursor(owner, cursor.createdAt(), cursor.id(), page);
        boolean hasMore = rows.size() > safeLimit;
        List<NotificationEntity> pageRows = rows.stream().limit(safeLimit).toList();
        List<NotificationRecord> items = pageRows.stream().map(this::record).toList();
        NotificationEntity last = pageRows.isEmpty() ? null : pageRows.get(pageRows.size() - 1);
        String next = hasMore && last != null ? encode(owner, last) : null;
        return NotificationPageResponse.builder().items(items).limit(safeLimit).nextToken(next).hasMore(hasMore).build();
    }

    @Transactional(readOnly = true)
    public NotificationRecord getById(String userId, String id) {
        NotificationEntity entity = owned(userId, id);
        if (entity.getDeletedAt() != null) throw new AppException(ErrorCode.NOTIFICATION_NOT_FOUND);
        return record(entity);
    }

    @Transactional(readOnly = true)
    public long unreadCount(String userId) {
        return repository.countUnread(UUID.fromString(userId));
    }

    @Transactional
    public void markAllRead(String userId) {
        repository.markAllRead(UUID.fromString(userId));
    }

    @Transactional
    public void markAsRead(String userId, String id) {
        NotificationEntity notification = active(userId, id);
        notification.markRead(Instant.now());
    }

    @Transactional
    public void markAsUnread(String userId, String id) {
        active(userId, id).markUnread();
    }

    @Transactional
    public void softDelete(String userId, String id) {
        NotificationEntity notification = owned(userId, id);
        if (notification.getDeletedAt() != null) throw new AppException(ErrorCode.NOTIFICATION_ALREADY_DELETED);
        notification.softDelete(Instant.now());
    }

    @Transactional
    public void restore(String userId, String id) {
        NotificationEntity notification = owned(userId, id);
        if (notification.getDeletedAt() == null) throw new AppException(ErrorCode.NOTIFICATION_NOT_DELETED);
        notification.restore();
    }

    private NotificationEntity owned(String userId, String id) {
        UUID owner = UUID.fromString(userId);
        UUID notificationId;
        try { notificationId = UUID.fromString(id); }
        catch (RuntimeException exception) { throw new AppException(ErrorCode.NOTIFICATION_NOT_FOUND); }
        NotificationEntity notification = repository.findById(notificationId)
                .orElseThrow(() -> new AppException(ErrorCode.NOTIFICATION_NOT_FOUND));
        if (!owner.equals(notification.getUserId())) throw new AppException(ErrorCode.NOTIFICATION_NOT_FOUND);
        return notification;
    }

    private NotificationEntity active(String userId, String id) {
        NotificationEntity notification = owned(userId, id);
        if (notification.getDeletedAt() != null) throw new AppException(ErrorCode.NOTIFICATION_NOT_FOUND);
        return notification;
    }

    private NotificationRecord record(NotificationEntity entity) {
        return NotificationRecord.builder().id(entity.getId().toString()).userId(entity.getUserId().toString())
                .type(entity.getType()).title(entity.getTitle()).message(entity.getContent())
                .relatedEntityId(entity.getReferenceId())
                .relatedEntityType(entity.getReferenceType()).read(entity.isRead())
                .deleted(entity.getDeletedAt() != null).createdAt(entity.getCreatedAt())
                .readAt(entity.getReadAt()).build();
    }

    private static String encode(UUID owner, NotificationEntity last) {
        String value = owner + "|" + last.getCreatedAt() + "|" + last.getId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decodeCursor(UUID owner, String token) {
        try {
            if (token == null || token.isBlank() || token.length() > 512) throw new IllegalArgumentException();
            String[] parts = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 3) throw new IllegalArgumentException();
            if (!owner.equals(UUID.fromString(parts[0]))) throw new AppException(ErrorCode.PAGINATION_TOKEN_USER_MISMATCH);
            return new Cursor(Instant.parse(parts[1]), UUID.fromString(parts[2]));
        } catch (AppException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new AppException(ErrorCode.INVALID_PAGINATION_TOKEN);
        }
    }

    private record Cursor(Instant createdAt, UUID id) {}
}
