package com.moldy.moldymarket.dispute.service;

import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.OrderStatus;
import java.time.Instant;
import java.util.Optional;

public final class DisputeEligibility {
    private DisputeEligibility() {}

    public static Optional<ErrorCode> rejection(Order order, Instant now) {
        var status = order.getStatus();
        if (status == OrderStatus.COMPLETED) {
            if (order.getReturnDeadline() == null || !now.isBefore(order.getReturnDeadline())) {
                return Optional.of(ErrorCode.DISPUTE_PERIOD_EXPIRED);
            }
        } else if (order.getPaidAt() == null || (status != OrderStatus.CONFIRMED
                && status != OrderStatus.SHIPPING && status != OrderStatus.DELIVERED)) {
            return Optional.of(ErrorCode.INVALID_ORDER_STATE);
        }
        return order.getSellerId() == null ? Optional.of(ErrorCode.INVALID_ORDER) : Optional.empty();
    }
}
