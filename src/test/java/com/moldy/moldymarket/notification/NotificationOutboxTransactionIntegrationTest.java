package com.moldy.moldymarket.notification;

import com.moldy.moldymarket.notification.listener.NotificationEventListener;
import com.moldy.moldymarket.notification.publisher.NotificationPublisher;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.moldy.moldymarket.payment.event.PaymentCompletedEvent;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "checkout.expiration.enabled=false",
        "sePay.bank.name=VCB",
        "sePay.bank.account=0000000001",
        "sePay.webhook.secret-key=outbox-test-only",
        "security.jwt.secret=outbox-test-secret-with-at-least-32-bytes",
        "admin.password=outbox-test-only",
        "notifications.outbox.enabled=true",
        "outbox.publisher.interval=1h"
})
@Testcontainers
@DirtiesContext
@Import({NotificationOutboxTransactionIntegrationTest.TransactionalPublisher.class,
        NotificationOutboxTransactionIntegrationTest.TransactionFixture.class})
class NotificationOutboxTransactionIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16")
            .withCopyFileToContainer(
                    org.testcontainers.utility.MountableFile.forHostPath("deploy/sql/notification_outbox.sql"),
                    "/docker-entrypoint-initdb.d/001-notification-outbox.sql");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "create");
    }

    @MockitoBean NotificationPublisher queue;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEventPublisher events;
    @Autowired TransactionalPublisher publisher;
    @Autowired TransactionFixture fixtures;

    @BeforeEach
    void clearOutbox() {
        jdbc.update("DELETE FROM notification_outbox");
        jdbc.update("DELETE FROM notifications");
    }

    @Test
    void businessTransactionCommitCreatesNotificationAndOutbox() {
        UUID payerId = persistUser();
        PaymentCompletedEvent event = paymentEvent(payerId);

        publisher.commit(event);

        assertThat(notificationCount(event)).isEqualTo(1);
        assertThat(outboxCount(event)).isEqualTo(1);
    }

    @Test
    void businessTransactionRollbackLeavesNeitherRecord() {
        UUID payerId = persistUser();
        PaymentCompletedEvent event = paymentEvent(payerId);

        assertThatThrownBy(() -> publisher.rollback(event)).isInstanceOf(IllegalStateException.class);

        assertThat(notificationCount(event)).isZero();
        assertThat(outboxCount(event)).isZero();
    }

    @Test
    void outsideTransactionFallbackCreatesNotificationAndOutbox() {
        UUID payerId = persistUser();
        PaymentCompletedEvent event = paymentEvent(payerId);

        events.publishEvent(event);

        assertThat(notificationCount(event)).isEqualTo(1);
        assertThat(outboxCount(event)).isEqualTo(1);
    }

    @Test
    void duplicateOutsideEventIsDeduplicatedByStableIds() {
        UUID payerId = persistUser();
        PaymentCompletedEvent event = paymentEvent(payerId);

        events.publishEvent(event);
        events.publishEvent(event);

        assertThat(notificationCount(event)).isEqualTo(1);
        assertThat(outboxCount(event)).isEqualTo(1);
    }

    @Test
    void allListenerEntryPointsUseBeforeCommitAndRequiredFallback() throws Exception {
        for (String name : new String[]{
                "onOrderCreated", "onPaymentSucceeded", "onAppraisalCompleted",
                "onDisputeResolved", "onWithdrawalChanged", "onAccountStatusChanged",
                "onOfferStatusChanged"
        }) {
            Method method = java.util.Arrays.stream(NotificationEventListener.class.getMethods())
                    .filter(candidate -> candidate.getName().equals(name))
                    .findFirst().orElseThrow();
            Transactional transactional = method.getAnnotation(Transactional.class);
            TransactionalEventListener listener = method.getAnnotation(TransactionalEventListener.class);
            assertThat(transactional).isNotNull();
            assertThat(transactional.propagation()).isEqualTo(Propagation.REQUIRED);
            assertThat(listener).isNotNull();
            assertThat(listener.phase()).isEqualTo(TransactionPhase.BEFORE_COMMIT);
            assertThat(listener.fallbackExecution()).isTrue();
        }
    }

    private UUID persistUser() {
        return fixtures.persistUser();
    }

    private PaymentCompletedEvent paymentEvent(UUID payerId) {
        return new PaymentCompletedEvent(UUID.randomUUID(), UUID.randomUUID(), payerId,
                new BigDecimal("100000.00"), Instant.now());
    }

    private int notificationCount(PaymentCompletedEvent event) {
        return jdbc.queryForObject("select count(*) from notifications n where n.id = ?",
                Integer.class, notificationId(event));
    }

    private int outboxCount(PaymentCompletedEvent event) {
        String eventId = notificationEventId(event);
        return jdbc.queryForObject("select count(*) from notification_outbox where event_id = ?",
                Integer.class, eventId);
    }

    private UUID notificationId(PaymentCompletedEvent event) {
        String identity = "PaymentCompleted:" + event.paymentId() + ":completed:" + event.payerId();
        return UUID.nameUUIDFromBytes(("notification:" + identity).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String notificationEventId(PaymentCompletedEvent event) {
        String identity = "PaymentCompleted:" + event.paymentId() + ":completed:" + event.payerId();
        return UUID.nameUUIDFromBytes(("event:" + identity).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    @Service
    static class TransactionFixture {
        @jakarta.persistence.PersistenceContext
        private jakarta.persistence.EntityManager em;

        @Transactional
        UUID persistUser() {
            User user = new User();
            user.setEmail("outbox-" + UUID.randomUUID() + "@example.test");
            user.setFullName("Outbox test");
            user.setStatus(UserStatus.ACTIVE);
            em.persist(user);
            em.flush();
            return user.getId();
        }
    }

    @Service
    static class TransactionalPublisher {
        private final ApplicationEventPublisher events;

        TransactionalPublisher(ApplicationEventPublisher events) {
            this.events = events;
        }

        @Transactional
        void commit(PaymentCompletedEvent event) {
            events.publishEvent(event);
        }

        @Transactional
        void rollback(PaymentCompletedEvent event) {
            events.publishEvent(event);
            throw new IllegalStateException("force rollback");
        }
    }
}
