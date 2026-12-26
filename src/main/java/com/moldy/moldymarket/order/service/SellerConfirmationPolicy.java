package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

@Component
public class SellerConfirmationPolicy {
    private final Duration window;

    public SellerConfirmationPolicy(@Value("${order.confirmation.timeout-hours:24}") long hours) {
        if (hours < 1) throw new IllegalArgumentException("order.confirmation.timeout-hours must be positive");
        this.window = Duration.ofHours(hours);
    }

    public Instant cutoff(Instant now) {
        return now.minus(window);
    }

    public Instant deadline(Order order, PaymentMethod method) {
        if (order.getStatus() != OrderStatus.PENDING_CONFIRMED) return null;
        Instant start = method == PaymentMethod.ONLINE_BANKING ? order.getPaidAt()
                : method == PaymentMethod.COD && order.getPaidAt() == null ? order.getCreatedAt() : null;
        return start == null ? null : start.plus(window);
    }

    public boolean expired(Order order, PaymentMethod method, Instant now) {
        Instant deadline = deadline(order, method);
        return deadline != null && !now.isBefore(deadline);
    }
}
