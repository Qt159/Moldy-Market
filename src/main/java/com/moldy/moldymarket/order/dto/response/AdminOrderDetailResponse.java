package com.moldy.moldymarket.order.dto.response;

import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.enums.CancelReasonCode;
import com.moldy.moldymarket.order.enums.CancelledBy;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record AdminOrderDetailResponse(
        UUID id,
        String orderCode,
        OrderStatus status,
        BigDecimal totalAmount,
        PaymentMethod paymentMethod,
        PaymentStatus paymentStatus,
        Instant createdAt,
        Instant confirmedAt,
        Instant shippedAt,
        Instant deliveredAt,
        Instant paidAt,
        Instant completedAt,
        Instant cancelledAt,
        CancelledBy cancelledBy,
        CancelReasonCode cancelReasonCode,
        String cancelReason,
        BigDecimal refundedAmount,
        RefundStatus refundStatus,
        Instant confirmationDeadline,
        List<Item> items
) {
    public enum RefundStatus { NOT_APPLICABLE, REFUNDED, RECONCILIATION_REQUIRED }

    private static RefundStatus refundStatus(OrderResponse order) {
        if (order.refundedAmount() != null) return RefundStatus.REFUNDED;
        if (order.status() == OrderStatus.REFUNDED
                || (order.status() == OrderStatus.CANCELLED && order.paidAt() != null)) {
            return RefundStatus.RECONCILIATION_REQUIRED;
        }
        return RefundStatus.NOT_APPLICABLE;
    }
    public record Item(Long id, String productName, BigDecimal unitPrice, int quantity) {}

    public static AdminOrderDetailResponse from(OrderResponse order) {
        var items = order.items().stream()
                .map(item -> new Item(
                        item.id(), item.productName(), item.unitPrice(), item.quantity()))
                .toList();

        return new AdminOrderDetailResponse(
                order.id(), order.orderCode(), order.status(), order.totalAmount(),
                order.paymentMethod(), order.paymentStatus(),
                order.createdAt(), order.confirmedAt(), order.shippedAt(),
                order.deliveredAt(), order.paidAt(), order.completedAt(),
                order.cancelledAt(), order.cancelledBy(), order.cancelReasonCode(), order.cancelReason(),
                order.refundedAmount(), refundStatus(order), order.confirmationDeadline(), items);
    }
}
