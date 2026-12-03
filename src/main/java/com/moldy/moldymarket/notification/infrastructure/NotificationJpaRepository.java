package com.moldy.moldymarket.notification.infrastructure;

import com.moldy.moldymarket.notification.domain.NotificationEntity;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;

public interface NotificationJpaRepository extends JpaRepository<NotificationEntity, UUID> {
    @Modifying
    @Query(value = """
            insert into notifications (id, user_id, type, title, content, reference_type, reference_id, is_read, created_at)
            values (:id, :userId, :type, :title, :content, :referenceType, :referenceId, false, :createdAt)
            on conflict (id) do nothing
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id, @Param("userId") UUID userId,
            @Param("type") String type, @Param("title") String title, @Param("content") String content,
            @Param("referenceType") String referenceType, @Param("referenceId") String referenceId,
            @Param("createdAt") Instant createdAt);

    @Query("select n from NotificationEntity n where n.userId = :userId and n.deletedAt is null order by n.createdAt desc, n.id desc")
    List<NotificationEntity> findFirstPage(@Param("userId") UUID userId, Pageable pageable);
    @Query("select n from NotificationEntity n where n.userId = :userId and n.deletedAt is null " +
            "and (n.createdAt < :createdAt or (n.createdAt = :createdAt and n.id < :id)) " +
            "order by n.createdAt desc, n.id desc")
    List<NotificationEntity> findAfterCursor(@Param("userId") UUID userId,
            @Param("createdAt") Instant createdAt, @Param("id") UUID id, Pageable pageable);
    @Query("select count(n) from NotificationEntity n where n.userId = :userId and n.deletedAt is null and n.read = false")
    long countUnread(@Param("userId") UUID userId);
    @Modifying
    @Query("update NotificationEntity n set n.read = true, n.readAt = CURRENT_TIMESTAMP where n.userId = :userId and n.deletedAt is null and n.read = false")
    int markAllRead(@Param("userId") UUID userId);
}
