package com.moldy.moldymarket.notification.listener;

import com.moldy.moldymarket.appraisal.report.event.AppraisalReportSubmittedEvent;
import com.moldy.moldymarket.dispute.event.DisputeStatusChangedEvent;
import com.moldy.moldymarket.notification.factory.NotificationEventFactory;
import com.moldy.moldymarket.notification.outbox.OutboxService;
import com.moldy.moldymarket.notification.service.NotificationService;
import com.moldy.moldymarket.offer.event.OfferEvent;
import com.moldy.moldymarket.order.event.OrderCreatedEvent;
import com.moldy.moldymarket.order.event.OrderStatusChangedEvent;
import com.moldy.moldymarket.order.event.SellerSettlementCompletedEvent;
import com.moldy.moldymarket.payment.event.PaymentCompletedEvent;
import com.moldy.moldymarket.user.event.UserAccountStatusChangedEvent;
import com.moldy.moldymarket.wallet.event.WithdrawalChangedEvent;
import com.moldy.shared.notification.NotificationEvent;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
public class NotificationEventListener {
    private final NotificationEventFactory factory;
    private final NotificationService notificationService;
    private final OutboxService outboxService;

    @Transactional(propagation = Propagation.REQUIRED)
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        persist(factory.from(event));
    }

    @Transactional(propagation = Propagation.REQUIRED)
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void onOrderCreated(OrderCreatedEvent event) { persist(factory.from(event)); }

    @Transactional(propagation = Propagation.REQUIRED)
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void onPaymentSucceeded(PaymentCompletedEvent event) { persist(factory.from(event)); }

    @Transactional(propagation = Propagation.REQUIRED)
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void onAppraisalCompleted(AppraisalReportSubmittedEvent event) { persist(factory.from(event)); }

    @Transactional(propagation = Propagation.REQUIRED)
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void onDisputeResolved(DisputeStatusChangedEvent event) { persist(factory.from(event)); }

    @Transactional(propagation = Propagation.REQUIRED)
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void onWithdrawalChanged(WithdrawalChangedEvent event) { persist(factory.from(event)); }

    @Transactional(propagation = Propagation.REQUIRED)
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void onAccountStatusChanged(UserAccountStatusChangedEvent event) { persist(factory.from(event)); }

    @Transactional(propagation = Propagation.REQUIRED)
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void onOfferStatusChanged(OfferEvent event) { persist(factory.from(event)); }

    @Transactional(propagation = Propagation.REQUIRED)
    @TransactionalEventListener(
            phase = TransactionPhase.BEFORE_COMMIT,
            fallbackExecution = true
    )
    public void onSellerSettlementCompleted(SellerSettlementCompletedEvent event) {
        persist(factory.from(event));
    }

    private void persist(List<NotificationEvent> events) {
        for (NotificationEvent event : events) notificationService.create(event);
        outboxService.enqueue(events.stream().filter(NotificationEvent::emailDeliveryEnabled).toList());
    }
}
