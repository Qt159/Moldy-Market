package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.order.entity.OrderStatusHistory;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.event.OrderCreatedEvent;
import com.moldy.moldymarket.order.event.OrderStatusChangedEvent;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.order.repository.OrderStatusHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class OrderHistoryListener {
    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final ApplicationEventPublisher events;

    // Record each transition immediately, in the transaction that changes the order.
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(OrderStatusChangedEvent event) {
        if (event.oldStatus() == event.newStatus()) return;
        var order = orders.findById(event.orderId()).orElseThrow();
        var entry = new OrderStatusHistory();
        entry.setOrderId(event.orderId());
        entry.setFromStatus(event.oldStatus());
        entry.setToStatus(event.newStatus());
        entry.setActorId(event.actorId());
        String note = event.note();
        if (note == null && (event.newStatus() == OrderStatus.CANCELLED || event.newStatus() == OrderStatus.REFUNDED)) {
            note = order.getCancelReason();
            if (note == null && order.getCancelReasonCode() != null) note = order.getCancelReasonCode().name();
        }
        // Preserve the full reason on the source entity. History has a 255-character column.
        if (note != null && note.codePointCount(0, note.length()) > 255) {
            note = note.substring(0, note.offsetByCodePoints(0, 255));
        }
        entry.setNote(note);
        history.save(entry);

        // Only actionable orders reach the seller. A pending QR is still just a reservation.
        if (event.newStatus() == OrderStatus.PENDING_CONFIRMED &&
                (event.oldStatus() == null || event.oldStatus() == OrderStatus.PENDING_PAYMENT)) {
            events.publishEvent(new OrderCreatedEvent(order.getId(), order.getBuyerId(),
                    order.getSellerId(), order.getOrderCode()));
        }
    }
}
