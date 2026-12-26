package com.moldy.moldymarket.order.mapper;

import com.moldy.moldymarket.dispute.repository.DisputeRepository;
import com.moldy.moldymarket.dispute.service.DisputeEligibility;
import com.moldy.moldymarket.order.dto.response.OrderResponse;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.order.service.SellerConfirmationPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class OrderResponseAssembler {
    private final OrderMapper orderMapper;
    private final PaymentRepository paymentRepository;
    private final OrderFundsRepository fundsRepository;
    private final DisputeRepository disputes;
    private final SellerConfirmationPolicy confirmationPolicy;

    public OrderResponse toResponse(Order order) {
        return toResponses(List.of(order)).get(0);
    }

    public List<OrderResponse> toResponses(List<Order> orders) {
        var checkoutIds = orders.stream().map(this::checkoutId)
                .filter(Objects::nonNull).distinct().toList();
        Map<UUID, Payment> payments = checkoutIds.isEmpty() ? Map.of()
                : paymentRepository.findAllByCheckoutGroupIdIn(checkoutIds).stream()
                .collect(Collectors.toMap(Payment::getCheckoutGroupId, Function.identity()));
        var cancelledIds = orders.stream()
                .filter(o -> o.getStatus() == OrderStatus.REFUNDED
                        || (o.getStatus() == OrderStatus.CANCELLED && o.getPaidAt() != null))
                .map(Order::getId).toList();
        Map<UUID, BigDecimal> refunds = cancelledIds.isEmpty() ? Map.of()
                : fundsRepository.findAllById(cancelledIds).stream()
                .filter(f -> f.getState() == OrderFunds.State.REFUNDED)
                .collect(Collectors.toMap(OrderFunds::getOrderId, OrderFunds::getBuyerPaidAmount));
        Instant now = Instant.now();
        var eligible = orders.stream().filter(o -> DisputeEligibility.rejection(o, now).isEmpty())
                .map(Order::getId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (!eligible.isEmpty()) eligible.removeAll(disputes.findBlockingOrderIds(eligible));
        return orders.stream().map(order -> {
            UUID checkoutId = checkoutId(order);
            return enrich(order, checkoutId == null ? null : payments.get(checkoutId),
                    order.getId() == null ? null : refunds.get(order.getId()), eligible.contains(order.getId()));
        }).toList();
    }

    private OrderResponse enrich(Order order, Payment payment, BigDecimal refundedAmount, boolean canOpenDispute) {
        var response = orderMapper.toOrderResponse(order);
        return new OrderResponse(
                response.id(), response.orderCode(), response.checkoutGroupId(),
                response.buyerId(), response.sellerId(), response.status(), response.storeId(),
                response.totalAmount(), response.receiverName(), response.receiverPhone(),
                response.shippingFee(), response.shippingAddress(), response.shopDiscount(),
                response.platformDiscount(), response.confirmedAt(), response.shippedAt(),
                response.deliveredAt(), response.returnDeadline(), response.completedAt(),
                response.cancelledAt(), response.createdAt(), response.items(),
                payment == null ? null : payment.getMethod(), paymentStatus(order, payment),
                order.getPaidAt(), order.getCancelledBy(), order.getCancelReasonCode(),
                order.getCancelReason(), refundedAmount, canOpenDispute,
                confirmationPolicy.deadline(order, payment == null ? null : payment.getMethod()));
    }

    private PaymentStatus paymentStatus(Order order, Payment payment) {
        if (payment == null || payment.getMethod() == null) return null;
        // COD is collected per order; the shared payment may still be pending for other orders.
        if (order.getPaidAt() != null) return PaymentStatus.SUCCESSFUL;
        if (payment.getMethod() == PaymentMethod.COD) {
            if (order.getStatus() == OrderStatus.CANCELLED || order.getStatus() == OrderStatus.EXPIRED)
                return PaymentStatus.FAILED;
            return PaymentStatus.PENDING;
        }
        return payment.getStatus();
    }

    private UUID checkoutId(Order order) {
        return order.getCheckoutGroup() == null ? null : order.getCheckoutGroup().getId();
    }
}
