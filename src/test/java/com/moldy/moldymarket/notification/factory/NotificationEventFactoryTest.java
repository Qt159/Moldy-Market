package com.moldy.moldymarket.notification.factory;

import com.moldy.moldymarket.appraisal.report.event.AppraisalReportSubmittedEvent;
import com.moldy.moldymarket.dispute.event.DisputeStatusChangedEvent;
import com.moldy.moldymarket.dispute.enums.DisputeStatus;
import com.moldy.moldymarket.order.event.OrderCreatedEvent;
import com.moldy.moldymarket.payment.event.PaymentCompletedEvent;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.user.event.UserAccountStatusChangedEvent;
import com.moldy.moldymarket.wallet.enums.WithdrawalStatus;
import com.moldy.moldymarket.wallet.event.WithdrawalChangedEvent;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.shared.notification.NotificationType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NotificationEventFactoryTest {
    private final NotificationEventFactory factory = new NotificationEventFactory(mock(UserRepository.class));

    @Test void mapsOrderPaymentAndAppraisalToTrustedRecipients() {
        UUID seller = UUID.randomUUID();
        assertThat(factory.from(new OrderCreatedEvent(UUID.randomUUID(), UUID.randomUUID(), seller, "MM-1")))
                .singleElement().satisfies(event -> {
                    assertThat(event.userId()).isEqualTo(seller.toString());
                    assertThat(event.type()).isEqualTo(NotificationType.ORDER_CREATED);
                });
        UUID payer = UUID.randomUUID();
        assertThat(factory.from(new PaymentCompletedEvent(UUID.randomUUID(), UUID.randomUUID(), payer,
                BigDecimal.TEN, Instant.now()))).singleElement()
                .satisfies(event -> assertThat(event.type()).isEqualTo(NotificationType.PAYMENT_SUCCEEDED));
        assertThat(factory.from(new AppraisalReportSubmittedEvent(UUID.randomUUID(), UUID.randomUUID(),
                seller, UUID.randomUUID()))).singleElement()
                .satisfies(event -> assertThat(event.type()).isEqualTo(NotificationType.APPRAISAL_COMPLETED));
    }

    @Test void mapsDisputeToBothParticipantsAndWithdrawalStatusToOwner() {
        UUID buyer = UUID.randomUUID(), seller = UUID.randomUUID();
        assertThat(factory.from(new DisputeStatusChangedEvent(UUID.randomUUID(), UUID.randomUUID(), buyer, seller,
                DisputeStatus.APPROVED)))
                .hasSize(2).allSatisfy(event -> assertThat(event.type()).isEqualTo(NotificationType.DISPUTE_RESOLVED));
        assertThat(factory.from(new DisputeStatusChangedEvent(UUID.randomUUID(), UUID.randomUUID(), buyer, seller,
                DisputeStatus.OPEN))).isEmpty();

        UUID owner = UUID.randomUUID();
        assertThat(factory.from(new WithdrawalChangedEvent(2L, owner, WithdrawalStatus.COMPLETED)))
                .singleElement().satisfies(event -> {
                    assertThat(event.userId()).isEqualTo(owner.toString());
                    assertThat(event.type()).isEqualTo(NotificationType.WITHDRAWAL_STATUS_CHANGED);
                });
    }

    @Test void resolvesEmailFromTrustedUserRecordOnlyForEmailEvents() {
        UserRepository users = mock(UserRepository.class);
        UUID payer = UUID.randomUUID();
        User user = new User();
        user.setId(payer);
        user.setEmail("buyer@example.test");
        when(users.findById(payer)).thenReturn(java.util.Optional.of(user));
        var factoryWithUsers = new NotificationEventFactory(users);

        var event = factoryWithUsers.from(new PaymentCompletedEvent(UUID.randomUUID(), UUID.randomUUID(), payer,
                BigDecimal.TEN, Instant.now())).get(0);

        assertThat(event.recipientEmail()).isEqualTo("buyer@example.test");
        assertThat(event.emailDeliveryEnabled()).isTrue();
        assertThat(event.eventId()).isNotEqualTo(event.notificationId());
    }

    @Test void retryKeepsBusinessIdentityButProducesDistinctIdsForEachIdentityKind() {
        UUID seller = UUID.randomUUID();
        var first = factory.from(new OrderCreatedEvent(UUID.randomUUID(), UUID.randomUUID(), seller, "MM-2")).get(0);
        var retry = factory.from(new OrderCreatedEvent(UUID.fromString(first.aggregateId()), UUID.randomUUID(), seller, "MM-2")).get(0);
        assertThat(retry.eventId()).isEqualTo(first.eventId());
        assertThat(retry.notificationId()).isEqualTo(first.notificationId());
        assertThat(first.eventType()).isEqualTo("OrderCreated");
        assertThat(first.schemaVersion()).isEqualTo(1);
        assertThat(first.emailDeliveryEnabled()).isFalse();
    }

    @Test void repeatedDisputeOutcomeAfterReopenHasAnotherTransitionIdentity() {
        UUID dispute = UUID.randomUUID(), order = UUID.randomUUID();
        UUID buyer = UUID.randomUUID(), seller = UUID.randomUUID();
        var first = factory.from(new DisputeStatusChangedEvent(dispute, order, buyer, seller,
                DisputeStatus.APPROVED, Instant.parse("2026-01-01T00:00:00Z"))).get(0);
        var reopened = factory.from(new DisputeStatusChangedEvent(dispute, order, buyer, seller,
                DisputeStatus.APPROVED, Instant.parse("2026-02-01T00:00:00Z"))).get(0);
        assertThat(reopened.eventId()).isNotEqualTo(first.eventId());
        assertThat(reopened.notificationId()).isNotEqualTo(first.notificationId());
    }

    @Test void accountLockMessageStatesTheEndOfATimedLockOrThatItIsPermanent() {
        UUID user = UUID.randomUUID();
        Instant until = Instant.parse("2026-12-10T03:00:00Z");
        var timed = factory.from(new UserAccountStatusChangedEvent(UUID.randomUUID(), user, UserStatus.LOCKED,
        "Spam", Instant.now(), until)).get(0);
        assertThat(timed.type()).isEqualTo(NotificationType.ACCOUNT_LOCKED);
        assertThat(timed.userId()).isEqualTo(user.toString());
        assertThat(timed.content()).contains("tự động mở lại vào 10:00 10/12/2026");
        var permanent = factory.from(new UserAccountStatusChangedEvent(UUID.randomUUID(), user, UserStatus.LOCKED,
        "Spam", Instant.now(), null)).get(0);
        assertThat(permanent.content()).contains("cho đến khi quản trị viên mở lại");
    }

    @Test void accountUnlockProducesAnUnlockNotificationAndIgnoresOtherStatuses() {
        UUID user = UUID.randomUUID();
        assertThat(factory.from(new UserAccountStatusChangedEvent(UUID.randomUUID(), user, UserStatus.ACTIVE,
        null, Instant.now(), null))).singleElement()
               .satisfies(event -> assertThat(event.type()).isEqualTo(NotificationType.ACCOUNT_UNLOCKED));
                assertThat(factory.from(new UserAccountStatusChangedEvent(UUID.randomUUID(), user,
                        UserStatus.PENDING_VERIFICATION, null, Instant.now(), null))).isEmpty();
    }
}
