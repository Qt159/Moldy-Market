package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.common.util.LikePatternUtils;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.order.dto.response.AdminOrderDetailResponse;
import com.moldy.moldymarket.order.dto.response.AdminOrderSummaryResponse;
import com.moldy.moldymarket.order.dto.response.OrderResponse;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.event.OrderStatusChangedEvent;
import com.moldy.moldymarket.order.mapper.OrderResponseAssembler;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.order.repository.OrderSpecifications;
import com.moldy.moldymarket.order.repository.CheckoutGroupRepository;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.cart.service.CartService;
import com.moldy.moldymarket.voucher.service.VoucherService;
import com.moldy.moldymarket.wallet.service.WalletService;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class OrderService {
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    OrderRepository orderRepository;
    CurrentUser currentUser;
    OrderResponseAssembler orderResponses;
    CheckoutGroupRepository checkoutGroupRepository;
    PaymentRepository paymentRepository;
    ProductRepository productRepository;
    StoreRepository storeRepository;
    CartService cartService;
    ApplicationEventPublisher applicationEventPublisher;
    VoucherService voucherService;
    WalletService walletService;

    @Transactional(readOnly = true)
    public PagedResponse<AdminOrderSummaryResponse> getAdminOrders(OrderStatus status, Pageable requestedPage) {
        return getAdminOrders(status, null, null, null, requestedPage);
    }

    @Transactional(readOnly = true)
    public PagedResponse<AdminOrderSummaryResponse> getAdminOrders(
            OrderStatus status,
            String keyword,
            LocalDate from,
            LocalDate to,
            Pageable requestedPage
    ) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "from must not be after to");
        }

        var sort = Sort.by(Sort.Direction.DESC, "createdAt", "id");
        var pageable = PageRequest.of(requestedPage.getPageNumber(), requestedPage.getPageSize(), sort);

        String keywordPattern = LikePatternUtils.toContainsPattern(keyword);
        Instant fromInstant = from == null ? null : from.atStartOfDay(VN_ZONE).toInstant();
        Instant toInstant = to == null ? null : to.plusDays(1).atStartOfDay(VN_ZONE).toInstant();

        if (keywordPattern == null && fromInstant == null && toInstant == null) {
            var orders = status == null
                    ? orderRepository.findAllProjectedBy(pageable)
                    : orderRepository.findAllProjectedByStatus(status, pageable);
            return PagedResponse.of(orders, orders.getContent(), pageable);
        }

        Specification<Order> spec = OrderSpecifications.hasStatus(status)
                .and(OrderSpecifications.orderCodeContains(keywordPattern))
                .and(OrderSpecifications.createdFrom(fromInstant))
                .and(OrderSpecifications.createdBefore(toInstant));

        var orders = orderRepository.findAll(spec, pageable);
        var content = orders.getContent().stream()
                .map(order -> new AdminOrderSummaryResponse(
                        order.getId(),
                        order.getOrderCode(),
                        order.getStatus(),
                        order.getTotalAmount(),
                        order.getCreatedAt()
                ))
                .toList();

        return PagedResponse.of(orders, content, pageable);
    }

    @Transactional(readOnly = true)
    public AdminOrderDetailResponse getAdminOrderDetail(UUID orderId) {
        var order = orderRepository.findById(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));

        return AdminOrderDetailResponse.from(orderResponses.toResponse(order));
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getAllOrderByBuyerId(){
        var user = currentUser.findCurrentUser();
        var orders = orderRepository.findAllByBuyerIdOrderByCreatedAtDesc(user.getId());
        if(orders.isEmpty())
            throw new AppException(ErrorCode.ORDER_LIST_NOT_FOUND);
        return orderResponses.toResponses(orders);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrderById(UUID orderId){
        var order = orderRepository.findById(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));
        requireBuyer(order);
        return orderResponses.toResponse(order);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public OrderResponse receivedCOD(UUID orderId){
        var locked = lockOrder(orderId);
        var order = locked.order();
        if (locked.payment().getMethod() != PaymentMethod.COD) throw invalidState();
        if (order.getPaidAt() != null) return orderResponses.toResponse(order);
        if (order.getStatus() != OrderStatus.DELIVERED) throw new AppException(ErrorCode.ORDER_NOT_DELIVERED);
        if (locked.checkout().getStatus() != CheckoutGroupStatus.PAY_ON_DELIVERY
                || locked.payment().getStatus() != PaymentStatus.PENDING) throw invalidState();
        Instant now = Instant.now();
        var ids = productIds(List.of(order));
        for (UUID productId : ids) {
            productRepository.findByIdForUpdate(productId)
                    .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND))
                    .completeReservationFor(locked.checkout().getId(), now);
        }
        OrderStatus oldStatus = order.getStatus();
        order.confirmReceived();
        order.setPaidAt(now);
        updateCodGroup(locked.checkout(), locked.payment(), now);
        cartService.removePurchasedItems(order.getBuyerId(), ids);
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(), order.getBuyerId(), order.getSellerId(), null,
                oldStatus, order.getStatus()));
        return orderResponses.toResponse(order);
    }

    @Transactional(timeout = 30)
    public OrderResponse confirmOrder(UUID orderId) {
        var locked = lockOrder(orderId);
        var order = locked.order();
        UUID userId = currentUser.findCurrentUser().getId();
        boolean isOwner = order.getStoreId() == null
                ? order.getSellerId().equals(userId)
                : storeRepository.findById(order.getStoreId())
                .map(store -> store.getOwnerId().equals(userId)).orElse(false);
        if (!isOwner) throw new AppException(ErrorCode.ORDER_NOT_EXISTED);
        if (locked.payment().getMethod() != PaymentMethod.COD) throw invalidState();
        if (order.getStatus() == OrderStatus.CONFIRMED) return orderResponses.toResponse(order);
        if (order.getStatus() != OrderStatus.PENDING_CONFIRMED) throw invalidState();
        OrderStatus oldStatus = order.getStatus();
        order.setStatus(OrderStatus.CONFIRMED);
        order.setConfirmedAt(Instant.now());
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(), order.getBuyerId(), order.getSellerId(), null,
                oldStatus, OrderStatus.CONFIRMED));
        return orderResponses.toResponse(order);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(timeout = 30)
    public OrderResponse startShipping(UUID orderId) {
        var order = lockOrder(orderId).order();
        if (order.getStatus() == OrderStatus.SHIPPING) return orderResponses.toResponse(order);
        if (order.getStatus() != OrderStatus.CONFIRMED) throw invalidState();
        OrderStatus oldStatus = order.getStatus();
        order.setStatus(OrderStatus.SHIPPING);
        order.setShippedAt(Instant.now());
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(), order.getBuyerId(), order.getSellerId(), null,
                oldStatus, OrderStatus.SHIPPING));
        return orderResponses.toResponse(order);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(timeout = 30)
    public OrderResponse markDelivered(UUID orderId) {
        var locked = lockOrder(orderId);
        var order = locked.order();
        if (order.getStatus() == OrderStatus.DELIVERED || order.getStatus() == OrderStatus.COMPLETED)
            return orderResponses.toResponse(order);
        if (order.getStatus() != OrderStatus.SHIPPING) throw invalidState();
        OrderStatus oldStatus = order.getStatus();
        order.setStatus(OrderStatus.DELIVERED);
        order.setDeliveredAt(Instant.now());
        if (locked.payment().getMethod() == PaymentMethod.ONLINE_BANKING) {
            order.confirmReceived();
        }
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(), order.getBuyerId(), order.getSellerId(), null,
                oldStatus, order.getStatus()));
        return orderResponses.toResponse(order);
    }

    @Transactional(timeout = 30)
    public OrderResponse cancelOrderFromBuyer(UUID orderId) {
        var locked = lockOrder(orderId);
        var order = locked.order();
        requireBuyer(order);
        if (order.getStatus() == OrderStatus.CANCELLED) return orderResponses.toResponse(order);
        if (locked.payment().getStatus() != PaymentStatus.PENDING) throw invalidState();
        Instant now = Instant.now();
        List<Order> cancelled;
        if (locked.payment().getMethod() == PaymentMethod.ONLINE_BANKING) {
            if (locked.checkout().getStatus() != CheckoutGroupStatus.PENDING_PAYMENT
                    || locked.checkout().getOrders().stream().anyMatch(o -> o.getStatus() != OrderStatus.PENDING_PAYMENT))
                throw invalidState();
            // One bank QR pays the entire group; cancelling any unpaid order invalidates it all.
            cancelled = locked.checkout().getOrders();
        } else {
            if (locked.checkout().getStatus() != CheckoutGroupStatus.PAY_ON_DELIVERY
                    || (order.getStatus() != OrderStatus.PENDING_CONFIRMED && order.getStatus() != OrderStatus.CONFIRMED))
                throw invalidState();
            cancelled = List.of(order);
        }
        for (UUID productId : productIds(cancelled)) {
            productRepository.findByIdForUpdate(productId)
                    .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND))
                    .releaseReservationFor(locked.checkout().getId(), now);
        }
        for (Order item : cancelled) {
            OrderStatus oldStatus = item.getStatus();
            item.setStatus(OrderStatus.CANCELLED);
            item.setCancelledAt(now);
            item.setUpdatedAt(now);
            applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                    item.getId(), item.getBuyerId(), item.getSellerId(), item.getBuyerId(),
                    oldStatus, OrderStatus.CANCELLED));
        }
        if (locked.payment().getMethod() == PaymentMethod.ONLINE_BANKING) {
            locked.checkout().setStatus(CheckoutGroupStatus.CANCELLED);
            locked.payment().setStatus(PaymentStatus.FAILED);
            locked.payment().setUpdatedAt(now);
            if (locked.checkout().getVoucherId() != null) {
                voucherService.releaseReservation(locked.checkout().getVoucherId());
            }
        } else {
            CheckoutGroupStatus previousGroupStatus = locked.checkout().getStatus();
            updateCodGroup(locked.checkout(), locked.payment(), now);
            if (previousGroupStatus != CheckoutGroupStatus.CANCELLED
                    && locked.checkout().getStatus() == CheckoutGroupStatus.CANCELLED
                    && locked.checkout().getVoucherId() != null) {
                voucherService.restoreConsumed(locked.checkout().getVoucherId());
            }
        }
        return orderResponses.toResponse(order);
    }

    @Transactional
    public OrderResponse confirmReceivedByBuyer(UUID orderId) {
        var locked = lockOrder(orderId);
        var order = locked.order();
        requireBuyer(order);

        if(order.getStatus() == OrderStatus.COMPLETED) {
            return orderResponses.toResponse(order);
        }
        if (order.getStatus() != OrderStatus.DELIVERED) {
            throw new AppException(ErrorCode.ORDER_NOT_DELIVERED);
        }

        Instant now = Instant.now();
        OrderStatus oldStatus = order.getStatus();

        if (order.getPaidAt() == null) {
            var ids = productIds(List.of(order));
            for (UUID productId : ids) {
                productRepository.findByIdForUpdate(productId)
                        .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND))
                        .completeReservationFor(locked.checkout().getId(), now);
            }
            order.setPaidAt(now);
            if (locked.payment().getMethod() == PaymentMethod.COD) {
                updateCodGroup(locked.checkout(), locked.payment(), now);
            }
            cartService.removePurchasedItems(order.getBuyerId(), ids);
        }

        order.confirmReceived();
        order.setUpdatedAt(now);

        walletService.creditSellerPayout(
                order.getSellerId(),
                order.getId(),
                order.getOrderCode(),
                order.getTotalAmount()
        );

        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(),
                order.getBuyerId(),
                order.getSellerId(),
                order.getBuyerId(),
                oldStatus,
                OrderStatus.COMPLETED
        ));

        return orderResponses.toResponse(order);
    }

    private LockedOrder lockOrder(UUID orderId) {
        UUID checkoutId = orderRepository.findCheckoutGroupIdByOrderId(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));
        var checkout = checkoutGroupRepository.findByIdForUpdate(checkoutId)
                .orElseThrow(() -> new AppException(ErrorCode.CHECKOUT_GROUP_NOT_EXISTED));
        var payment = paymentRepository.findByCheckoutGroupIdForUpdate(checkoutId)
                .orElseThrow(() -> new AppException(ErrorCode.PAYMENT_NOT_EXISTED));
        var order = checkout.getOrders().stream().filter(item -> orderId.equals(item.getId()))
                .findFirst().orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));
        return new LockedOrder(checkout, order, payment);
    }

    private void requireBuyer(Order order) {
        if (!order.getBuyerId().equals(currentUser.findCurrentUser().getId()))
            throw new AppException(ErrorCode.ORDER_NOT_EXISTED);
    }

    private List<UUID> productIds(List<Order> orders) {
        return orders.stream().flatMap(order -> order.getOrderItems().stream())
                .map(item -> item.getProductId()).distinct().sorted().toList();
    }

    private void updateCodGroup(CheckoutGroup checkout, Payment payment, Instant now) {
        var payable = checkout.getOrders().stream().filter(order -> order.getStatus() != OrderStatus.CANCELLED).toList();
        BigDecimal total = payable.stream().map(Order::getTotalAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        checkout.setTotalAmount(total);
        payment.setAmount(total);
        payment.setUpdatedAt(now);
        if (payable.isEmpty()) {
            checkout.setStatus(CheckoutGroupStatus.CANCELLED);
            payment.setStatus(PaymentStatus.FAILED);
        } else if (payable.stream().allMatch(order -> order.getPaidAt() != null)) {
            checkout.markPaid();
            payment.setStatus(PaymentStatus.SUCCESSFUL);
            payment.setPaidAt(payable.stream().map(Order::getPaidAt).max(Instant::compareTo).orElseThrow());
        }
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public void completeDisputeOrder(UUID orderId) {
        if (orderRepository.revertDisputed(orderId, Instant.now()) != 1) throw invalidState();
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public void refundDisputeOrder(UUID orderId) {
        if (orderRepository.markRefunded(orderId, Instant.now()) != 1) throw invalidState();
    }

    private AppException invalidState() { return new AppException(ErrorCode.INVALID_ORDER_STATE); }
    private record LockedOrder(CheckoutGroup checkout, Order order, Payment payment) {}
}
