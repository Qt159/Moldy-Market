package com.moldy.moldymarket.notification.outbox;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.moldy.shared.notification.NotificationEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/** Adds notification payloads to PostgreSQL in the caller's business transaction. */
@Slf4j
@Service
public class OutboxService {

    private final OutboxRepository repository;
    private final ObjectMapper objectMapper;
    private final boolean enabled;

    public OutboxService(OutboxRepository repository, ObjectMapper objectMapper,
            @Value("${notifications.outbox.enabled:false}") boolean enabled) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(List<NotificationEvent> events) {
        if (!enabled) return;
        for (NotificationEvent event : events) {
            enqueue(event);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(NotificationEvent event) {
        if (!enabled) return;
        if (event == null || !event.emailDeliveryEnabled()) return;

        try {
            String payload = objectMapper.writeValueAsString(event);
            repository.enqueue(UUID.randomUUID(), event, payload);

        } catch (JacksonException exception) {
            throw new IllegalStateException("Failed to serialize notification event", exception);
        } catch (Exception exception) {
            // Other unexpected errors should still rollback transaction for safety
            log.error(
                "Unexpected error enqueueing notification. Transaction will rollback. " +
                "notificationId={}, type={}",
                event.notificationId(),
                event.type(),
                exception
            );
            throw new IllegalStateException("Failed to enqueue notification event", exception);
        }
    }

}
