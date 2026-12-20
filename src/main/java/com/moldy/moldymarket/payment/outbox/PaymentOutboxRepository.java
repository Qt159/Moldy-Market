package com.moldy.moldymarket.payment.outbox;

import com.moldy.moldymarket.payment.entity.PaymentOutboxEvent.EventType;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PaymentOutboxRepository {

    private static final int MAX_ERROR_LENGTH = 1000;

    private final NamedParameterJdbcTemplate jdbc;

    public PaymentOutboxRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ClaimedPaymentOutboxEvent(
            UUID id,
            String eventKey,
            EventType eventType,
            UUID aggregateId,
            String payload,
            int retryCount,
            UUID claimToken
    ) {
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(
            String eventKey,
            EventType eventType,
            UUID aggregateId,
            String payloadJson
    ) {
        jdbc.update("""
                INSERT INTO payment_outbox_events (
                    id, event_key, event_type, aggregate_id, payload,
                    status, retry_count, next_attempt_at, created_at, updated_at
                ) VALUES (
                    :id, :eventKey, :eventType, :aggregateId, CAST(:payload AS jsonb),
                    'PENDING', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
                )
                ON CONFLICT (event_key) DO NOTHING
                """, new MapSqlParameterSource()
                .addValue("id", UUID.randomUUID())
                .addValue("eventKey", eventKey)
                .addValue("eventType", eventType.name())
                .addValue("aggregateId", aggregateId)
                .addValue("payload", payloadJson == null || payloadJson.isBlank() ? "{}" : payloadJson));
    }

    @Transactional
    public List<ClaimedPaymentOutboxEvent> claimBatch(int batchSize, Duration lease, UUID claimToken) {
        return jdbc.query("""
                WITH candidates AS (
                    SELECT id
                    FROM payment_outbox_events
                    WHERE ((status = 'PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP)
                       OR (status = 'PROCESSING' AND (locked_until IS NULL OR locked_until <= CURRENT_TIMESTAMP)))
                      AND (locked_until IS NULL OR locked_until <= CURRENT_TIMESTAMP)
                    ORDER BY created_at, id
                    FOR UPDATE SKIP LOCKED
                    LIMIT :batchSize
                )
                UPDATE payment_outbox_events AS o
                SET status = 'PROCESSING',
                    lock_token = :claimToken,
                    locked_until = CURRENT_TIMESTAMP + (:leaseSeconds * INTERVAL '1 second'),
                    updated_at = CURRENT_TIMESTAMP
                FROM candidates
                WHERE o.id = candidates.id
                RETURNING o.id, o.event_key, o.event_type, o.aggregate_id, o.payload::text AS payload,
                          o.retry_count
                """, new MapSqlParameterSource()
                        .addValue("batchSize", batchSize)
                        .addValue("claimToken", claimToken)
                        .addValue("leaseSeconds", Math.max(lease.toSeconds(), 1L)),
                (rs, rowNum) -> new ClaimedPaymentOutboxEvent(
                        rs.getObject("id", UUID.class),
                        rs.getString("event_key"),
                        EventType.valueOf(rs.getString("event_type")),
                        rs.getObject("aggregate_id", UUID.class),
                        rs.getString("payload"),
                        rs.getInt("retry_count"),
                        claimToken));
    }

    @Transactional
    public Optional<ClaimedPaymentOutboxEvent> claimByEventKey(String eventKey, Duration lease, UUID claimToken) {
        List<ClaimedPaymentOutboxEvent> rows = jdbc.query("""
                WITH candidate AS (
                    SELECT id
                    FROM payment_outbox_events
                    WHERE event_key = :eventKey
                      AND ((status = 'PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP)
                       OR (status = 'PROCESSING' AND (locked_until IS NULL OR locked_until <= CURRENT_TIMESTAMP)))
                      AND (locked_until IS NULL OR locked_until <= CURRENT_TIMESTAMP)
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE payment_outbox_events AS o
                SET status = 'PROCESSING',
                    lock_token = :claimToken,
                    locked_until = CURRENT_TIMESTAMP + (:leaseSeconds * INTERVAL '1 second'),
                    updated_at = CURRENT_TIMESTAMP
                FROM candidate
                WHERE o.id = candidate.id
                RETURNING o.id, o.event_key, o.event_type, o.aggregate_id, o.payload::text AS payload,
                          o.retry_count
                """, new MapSqlParameterSource()
                        .addValue("eventKey", eventKey)
                        .addValue("claimToken", claimToken)
                        .addValue("leaseSeconds", Math.max(lease.toSeconds(), 1L)),
                (rs, rowNum) -> new ClaimedPaymentOutboxEvent(
                        rs.getObject("id", UUID.class),
                        rs.getString("event_key"),
                        EventType.valueOf(rs.getString("event_type")),
                        rs.getObject("aggregate_id", UUID.class),
                        rs.getString("payload"),
                        rs.getInt("retry_count"),
                        claimToken));
        return rows.stream().findFirst();
    }

    @Transactional
    public boolean markCompleted(UUID id, UUID claimToken) {
        return jdbc.update("""
                UPDATE payment_outbox_events
                SET status = 'COMPLETED',
                    completed_at = CURRENT_TIMESTAMP,
                    locked_until = NULL,
                    lock_token = NULL,
                    last_error = NULL,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = :id
                  AND status = 'PROCESSING'
                  AND lock_token = :claimToken
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("claimToken", claimToken)) == 1;
    }

    @Transactional
    public boolean recordFailure(
            UUID id,
            UUID claimToken,
            int maxRetries,
            Duration retryDelay,
            String errorMessage
    ) {
        return jdbc.update("""
                UPDATE payment_outbox_events
                SET retry_count = retry_count + 1,
                    status = CASE WHEN retry_count + 1 >= :maxRetries THEN 'DEAD_LETTER' ELSE 'PENDING' END,
                    next_attempt_at = CASE
                        WHEN retry_count + 1 >= :maxRetries THEN next_attempt_at
                        ELSE CURRENT_TIMESTAMP + (:delaySeconds * INTERVAL '1 second')
                    END,
                    locked_until = NULL,
                    lock_token = NULL,
                    last_error = :errorMessage,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = :id
                  AND status = 'PROCESSING'
                  AND lock_token = :claimToken
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("claimToken", claimToken)
                .addValue("maxRetries", maxRetries)
                .addValue("delaySeconds", Math.max(retryDelay.toSeconds(), 1L))
                .addValue("errorMessage", truncateError(errorMessage))) == 1;
    }

    private static String truncateError(String error) {
        if (error == null || error.isBlank()) {
            return "Unknown processing failure";
        }
        String trimmed = error.strip();
        return trimmed.length() > MAX_ERROR_LENGTH ? trimmed.substring(0, MAX_ERROR_LENGTH) : trimmed;
    }
}
