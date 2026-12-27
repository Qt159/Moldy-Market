package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.adminaudit.AdminAuditEntry.Action;
import com.moldy.moldymarket.adminaudit.AdminAuditService;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.common.util.LikePatternUtils;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.order.dto.response.AdminOrderDetailResponse;
import com.moldy.moldymarket.order.dto.response.AdminOrderSummaryResponse;
import com.moldy.moldymarket.order.dto.response.OrderResponse;
import com.moldy.moldymarket.order.dto.request.CancelOrderFromSellerRequest;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.offer.repository.OfferRepository;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.enums.CancelReasonCode;
import com.moldy.moldymarket.order.enums.CancelledBy;
import com.moldy.moldymarket.order.event.OrderStatusChangedEvent;
import com.moldy.moldymarket.order.mapper.OrderResponseAssembler;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.order.repository.OrderSpecifications;
import com.moldy.moldymarket.order.repository.CheckoutGroupRepository;
import com.moldy.moldymarket.order.repository.CheckoutVoucherRepository;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.entity.CheckoutVoucher;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.cart.service.CartService;
import com.moldy.moldymarket.voucher.service.VoucherService;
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
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class OrderService {
    private final AdminAuditService audit;
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Duration AUTO_COMPLETION_DELAY = Duration.ofHours(72);

    OrderRepository orderRepository;
    SellerConfirmationPolicy confirmationPolicy;
    CurrentUser currentUser;
    OrderResponseAssembler orderResponses;
    CheckoutGroupRepository checkoutGroupRepository;
    PaymentRepository paymentRepository;
    ProductRepository productRepository;
    StoreAccessGuard storeAccessGuard;
    OfferRepository offerRepository;
    CartService cartService;
    ApplicationEventPublisher applicationEventPublisher;
    VoucherService voucherService;
    OrderFundsService orderFundsService;
    CheckoutVoucherRepository checkoutVoucherRepository;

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
                .and(OrderSpecifications.adminKeywordContains(keywordPattern))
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
        if (orders.isEmpty()) return List.of();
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
        order.setPaidAt(now);
        orderFundsService.recordCollectedPayment(order);
        updateCodGroup(locked.checkout(), locked.payment(), now);
        cartService.removePurchasedItems(order.getBuyerId(), ids);
        audit.record(Action.ORDER_COD_COLLECT, orderId, OrderStatus.DELIVERED, OrderStatus.DELIVERED);
        return orderResponses.toResponse(order);
    }

    @Transactional(readOnly = true)
    public PagedResponse<OrderResponse> getPendingPersonalSales(int page) {
        if (page < 1 || (long) (page - 1) * 20 > Integer.MAX_VALUE) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        UUID sellerId = currentUser.findCurrentUser().getId();
        var pageable = PageRequest.of(page - 1, 20, Sort.by("createdAt", "id"));
        var result = orderRepository.findBySellerIdAndStoreIdIsNullAndStatus(
                sellerId, OrderStatus.PENDING_CONFIRMED, pageable);
        return PagedResponse.of(result, orderResponses.toResponses(result.getContent()), pageable);
    }

    @Transactional(timeout = 30)
    public OrderResponse confirmOrder(UUID orderId) {
        var locked = lockOrder(orderId);
        var order = locked.order();
        var payment = locked.payment();

        UUID userId = currentUser.findCurrentUser().getId();

        // 1. Validate seller ownership or store permission.
        boolean isOwner = order.getStoreId() == null
                ? order.getSellerId().equals(userId)
                : storeAccessGuard.hasStorePermission(
                order.getStoreId(),
                userId,
                PermissionConstants.ORDER_PROCESS
        );

        if (!isOwner) {
            throw new AppException(ErrorCode.ORDER_NOT_EXISTED);
        }

        // 2. Validate payment method and payment status.
        boolean isCod = payment.getMethod() == PaymentMethod.COD
                && payment.getStatus() == PaymentStatus.PENDING;

        boolean isPaidOnline =
                payment.getMethod() == PaymentMethod.ONLINE_BANKING
                        && hasConfirmedPayment(locked);

        if (!isCod && !isPaidOnline) {
            throw invalidState();
        }

        // 3. Idempotency: avoid confirming the same order twice.
        if (order.getStatus() == OrderStatus.CONFIRMED) {
            return orderResponses.toResponse(order);
        }

        // 4. Only orders awaiting seller confirmation are eligible.
        if (order.getStatus() != OrderStatus.PENDING_CONFIRMED) {
            throw invalidState();
        }

        // 5. Confirm the order.
        OrderStatus oldStatus = order.getStatus();
        Instant now = Instant.now();

        if (confirmationPolicy.expired(order, payment.getMethod(), now)) throw invalidState();
        order.setStatus(OrderStatus.CONFIRMED);
        order.setConfirmedAt(now);
        order.setUpdatedAt(now);

        // 6. Publish order status change event.
        applicationEventPublisher.publishEvent(
                new OrderStatusChangedEvent(
                        order.getId(),
                        order.getBuyerId(),
                        order.getSellerId(),
                        userId,
                        oldStatus,
                        OrderStatus.CONFIRMED
                )
        );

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
                order.getId(), order.getBuyerId(), order.getSellerId(), currentUser.findCurrentUser().getId(),
                oldStatus, OrderStatus.SHIPPING));
        return orderResponses.toResponse(order);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(timeout = 30)
    public OrderResponse markDelivered(UUID orderId) {
        var order = lockOrder(orderId).order();
        if (order.getStatus() == OrderStatus.DELIVERED || order.getStatus() == OrderStatus.COMPLETED)
            return orderResponses.toResponse(order);
        if (order.getStatus() != OrderStatus.SHIPPING) throw invalidState();
        OrderStatus oldStatus = order.getStatus();
        order.setStatus(OrderStatus.DELIVERED);
        order.setDeliveredAt(Instant.now());
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(), order.getBuyerId(), order.getSellerId(), currentUser.findCurrentUser().getId(),
                oldStatus, order.getStatus()));
        return orderResponses.toResponse(order);
    }

    @Transactional(timeout = 30)
    public OrderResponse cancelOrderFromSeller(UUID storeId, UUID orderId, CancelOrderFromSellerRequest request) {
        UUID actorId = currentUser.findCurrentUser().getId();
        storeAccessGuard.requireStoreAccess(storeId, actorId, PermissionConstants.ORDER_PROCESS);
        storeAccessGuard.requireStoreAccess(storeId, actorId, PermissionConstants.ORDER_CANCEL);
        var locked = lockOrder(orderId);
        var order = locked.order();
        var checkout = locked.checkout();
        var payment = locked.payment();
        if (!storeId.equals(order.getStoreId())) throw new AppException(ErrorCode.ORDER_NOT_EXISTED);

        boolean cod = payment.getMethod() == PaymentMethod.COD;
        if (cod && (checkout.getStatus() != CheckoutGroupStatus.PAY_ON_DELIVERY
                || payment.getStatus() != PaymentStatus.PENDING || order.getPaidAt() != null)) {
            throw invalidState();
        }
        Instant now = Instant.now();
        order.cancelBySeller(request.reasonCode(), request.reason(), now);
        if (cod) {
            updateCodGroup(checkout, payment, now);
        } else {
            // Keep the original successful payment intact for reconciliation.
            orderFundsService.refundSellerCancelledOrder(orderId, payment);
        }

        boolean hide = switch (request.reasonCode()) {
            case PRODUCT_DAMAGED, OUT_OF_STOCK, INCORRECT_LISTING -> true;
            default -> false;
        };
        releaseCancelledItems(order, checkout, cod, hide, now);
        restoreCancelledVouchers(checkout, order);
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                orderId, order.getBuyerId(), order.getSellerId(), actorId,
                OrderStatus.PENDING_CONFIRMED, OrderStatus.CANCELLED));
        return orderResponses.toResponse(order);
    }

    private void releaseCancelledItems(Order order, CheckoutGroup checkout, boolean cod, boolean hide, Instant now) {
        var ids = productIds(List.of(order));
        for (UUID id : ids) {
            var product = productRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND));
            if (cod) {
                if (!product.releaseReservationFor(checkout.getId(), now)) throw invalidState();
                if (hide && product.getStatus() == ProductStatus.ACTIVE) product.changeStatus(ProductStatus.HIDDEN);
            } else if (product.getStatus() == ProductStatus.SOLD) {
                product.changeStatus(hide ? ProductStatus.HIDDEN : ProductStatus.ACTIVE);
            }
        }
        offerRepository.findAllByCheckoutGroupIdAndProductIdIn(checkout.getId(), ids)
                .forEach(offer -> offer.unlinkCheckoutGroup(checkout.getId(), now));
    }

    private void restoreCancelledVouchers(CheckoutGroup checkout, Order cancelled) {
        if (checkout.getVoucherId() == null && appliedVoucherIds(checkout.getId()).isEmpty()) return;
        // Preserve the platform discount already allocated to every remaining order.
        var remaining = checkout.getOrders().stream()
                .filter(o -> o.getStatus() != OrderStatus.CANCELLED && o.getStatus() != OrderStatus.REFUNDED)
                .toList();
        if (remaining.isEmpty() || (cancelled.getStoreId() != null
                && remaining.stream().noneMatch(o -> cancelled.getStoreId().equals(o.getStoreId())))) {
            voucherService.restoreCancelledRedemptions(checkout.getId(), cancelled.getStoreId(), remaining.isEmpty());
        }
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
        List<UUID> cancelledProductIds = productIds(cancelled);
        for (UUID productId : cancelledProductIds) {
            productRepository.findByIdForUpdate(productId)
                    .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND))
                    .releaseReservationFor(locked.checkout().getId(), now);
        }
        offerRepository.findAllByCheckoutGroupIdAndProductIdIn(locked.checkout().getId(), cancelledProductIds)
                .forEach(offer -> offer.unlinkCheckoutGroup(locked.checkout().getId(), now));
        for (Order item : cancelled) {
            OrderStatus oldStatus = item.getStatus();
            item.setStatus(OrderStatus.CANCELLED);
            item.setCancelledBy(CancelledBy.BUYER);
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
            List<UUID> voucherIds = appliedVoucherIds(locked.checkout().getId());
            if (!voucherIds.isEmpty()) {
                voucherService.releaseReservations(voucherIds);
                voucherService.releaseRedemption(locked.checkout().getId());
            }
        } else {
            updateCodGroup(locked.checkout(), locked.payment(), now);
            restoreCancelledVouchers(locked.checkout(), order);
        }
        return orderResponses.toResponse(order);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(timeout = 30)
    public OrderResponse cancelOrderByAdmin(UUID orderId, String reason) {
        var locked = lockOrder(orderId);
        var order = locked.order();
        UUID adminId = currentUser.findCurrentUser().getId();
        String trimmedReason = reason == null || reason.isBlank() ? null : reason.trim();
        OrderStatus oldStatus = order.getStatus();

        if (order.getPaidAt() != null) {
            if (oldStatus == OrderStatus.PENDING_CONFIRMED) {
                if (trimmedReason == null) {
                    throw new AppException(ErrorCode.INVALID_REQUEST, "A cancellation reason is required");
                }
                orderFundsService.refundPendingOrderOfLockedSeller(orderId, locked.payment());
                order.setCancelReasonCode(CancelReasonCode.OTHER);
            } else if (oldStatus == OrderStatus.CONFIRMED || oldStatus == OrderStatus.SHIPPING
                    || oldStatus == OrderStatus.DELIVERED) {
                orderFundsService.refundCancelledOrder(orderId);
            } else {
                throw invalidState();
            }
            if (oldStatus == OrderStatus.PENDING_CONFIRMED || oldStatus == OrderStatus.CONFIRMED) {
                releaseCancelledItems(order, locked.checkout(), false, false, Instant.now());
            }
            restoreCancelledVouchers(locked.checkout(), order);
            if (trimmedReason != null) {
                order.setCancelReasonCode(CancelReasonCode.OTHER);
                order.setCancelReason(trimmedReason);
            }
            audit.record(Action.ORDER_ADMIN_CANCEL, orderId, oldStatus, OrderStatus.REFUNDED);
            applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                    order.getId(), order.getBuyerId(), order.getSellerId(), adminId,
                    oldStatus, OrderStatus.REFUNDED));
            return orderResponses.toResponse(order);
        }

        if (locked.payment().getMethod() != PaymentMethod.COD
                || locked.payment().getStatus() != PaymentStatus.PENDING
                || locked.checkout().getStatus() != CheckoutGroupStatus.PAY_ON_DELIVERY
                || (oldStatus != OrderStatus.PENDING_CONFIRMED
                && oldStatus != OrderStatus.CONFIRMED
                && oldStatus != OrderStatus.SHIPPING)) {
            throw invalidState();
        }

        Instant now = Instant.now();
        List<UUID> cancelledProductIds = productIds(List.of(order));
        for (UUID productId : cancelledProductIds) {
            productRepository.findByIdForUpdate(productId)
                    .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND))
                    .releaseReservationFor(locked.checkout().getId(), now);
        }
        offerRepository.findAllByCheckoutGroupIdAndProductIdIn(locked.checkout().getId(), cancelledProductIds)
                .forEach(offer -> offer.unlinkCheckoutGroup(locked.checkout().getId(), now));
        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelledBy(CancelledBy.ADMIN);
        order.setCancelledAt(now);
        if (trimmedReason != null) {
            order.setCancelReasonCode(CancelReasonCode.OTHER);
            order.setCancelReason(trimmedReason);
        }
        order.setUpdatedAt(now);

        updateCodGroup(locked.checkout(), locked.payment(), now);
        restoreCancelledVouchers(locked.checkout(), order);

        audit.record(Action.ORDER_ADMIN_CANCEL, orderId, oldStatus, OrderStatus.CANCELLED);
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(), order.getBuyerId(), order.getSellerId(), adminId,
                oldStatus, OrderStatus.CANCELLED));
        return orderResponses.toResponse(order);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public int cancelPendingConfirmedOrdersOfSeller(UUID sellerUserId, UUID actorId) {
        int cancelledCount = 0;
        for(UUID orderId : orderRepository.findPendingConfirmedIdsOfSeller(sellerUserId)){
            var locked = lockOrder(orderId);
            var order = locked.order();

            if(order.getStatus() != OrderStatus.PENDING_CONFIRMED
                    || locked.payment().getMethod() == PaymentMethod.ONLINE_BANKING
                    || locked.payment().getStatus() != PaymentStatus.PENDING
                    || locked.checkout().getStatus() != CheckoutGroupStatus.PAY_ON_DELIVERY){
                continue;
            }
            Instant now = Instant.now();
            List<UUID> cancelledProductIds = productIds(List.of(order));
            for (UUID productId : cancelledProductIds) {
                productRepository.findByIdForUpdate(productId)
                        .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND))
                        .releaseReservationFor(locked.checkout().getId(), now);

            }
            offerRepository.findAllByCheckoutGroupIdAndProductIdIn(locked.checkout().getId(), cancelledProductIds)
                    .forEach(offer -> offer.unlinkCheckoutGroup(locked.checkout().getId(), now));
            OrderStatus oldStatus = order.getStatus();
            order.setStatus(OrderStatus.CANCELLED);
            order.setCancelledBy(CancelledBy.SYSTEM);
            order.setCancelReasonCode(CancelReasonCode.OTHER);
            order.setCancelReason("Seller permanently locked");
            order.setCancelledAt(now);
            order.setUpdatedAt(now);
            applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                    order.getId(), order.getBuyerId(), order.getSellerId(), actorId,
                    oldStatus, OrderStatus.CANCELLED));
            updateCodGroup(locked.checkout(), locked.payment(), now);
            restoreCancelledVouchers(locked.checkout(), order);
            cancelledCount++;
        }
        return cancelledCount;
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

        if (!hasConfirmedPayment(locked)) throw invalidState();
        completeDeliveredOrder(order, order.getBuyerId());
        return orderResponses.toResponse(order);
    }

    @Transactional(readOnly = true)
    public List<UUID> findExpiredConfirmations(Instant now) {
        return orderRepository.findExpiredConfirmations(OrderStatus.PENDING_CONFIRMED, confirmationPolicy.cutoff(now));
    }

    @Transactional(timeout = 30)
    public void expireSellerConfirmation(UUID orderId, Instant now) {
        // Use the same checkout/payment locks as confirmation, cancellation and payment callbacks.
        var locked = lockOrder(orderId);
        var order = locked.order();
        var payment = locked.payment();
        var checkout = locked.checkout();
        if (!confirmationPolicy.expired(order, payment.getMethod(), now)) return;

        boolean cod = payment.getMethod() == PaymentMethod.COD;
        if (cod) {
            if (checkout.getStatus() != CheckoutGroupStatus.PAY_ON_DELIVERY
                    || payment.getStatus() != PaymentStatus.PENDING) return;
        } else {
            // Verify the captured payment and the exact order amount before releasing inventory.
            orderFundsService.refundUnconfirmedOrder(orderId, payment);
        }
        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelledBy(CancelledBy.SYSTEM);
        order.setCancelReasonCode(CancelReasonCode.OTHER);
        order.setCancelReason("Seller confirmation deadline expired");
        order.setCancelledAt(now);
        order.setUpdatedAt(now);
        if (cod) updateCodGroup(checkout, payment, now);
        releaseCancelledItems(order, checkout, cod, false, now);
        restoreCancelledVouchers(checkout, order);
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                orderId, order.getBuyerId(), order.getSellerId(), null,
                OrderStatus.PENDING_CONFIRMED, OrderStatus.CANCELLED));
    }

    @Transactional(readOnly = true)
    public List<UUID> findOrdersDueForAutomaticCompletion(Instant now) {
        return orderRepository.findDeliveredOrderIdsReadyForCompletion(
                OrderStatus.DELIVERED, now.minus(AUTO_COMPLETION_DELAY));
    }

    @Transactional
    public void autoCompleteDeliveredOrder(UUID orderId, Instant now) {
        var locked = lockOrder(orderId);
        var order = locked.order();
        if (order.getStatus() != OrderStatus.DELIVERED || !hasConfirmedPayment(locked)) return;

        Instant cutoff = now.minus(AUTO_COMPLETION_DELAY);
        if (order.getDeliveredAt() == null || order.getDeliveredAt().isAfter(cutoff)
                || order.getPaidAt().isAfter(cutoff)) return;

        completeDeliveredOrder(order, null);
    }

    private boolean hasConfirmedPayment(LockedOrder locked) {
        return locked.order().getPaidAt() != null
                && (locked.payment().getMethod() == PaymentMethod.COD
                || (locked.payment().getMethod() == PaymentMethod.ONLINE_BANKING
                && locked.payment().getStatus() == PaymentStatus.SUCCESSFUL));
    }

    private void completeDeliveredOrder(Order order, UUID actorId) {
        order.confirmReceived();
        order.setUpdatedAt(order.getCompletedAt());
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(),
                order.getBuyerId(),
                order.getSellerId(),
                actorId,
                OrderStatus.DELIVERED,
                OrderStatus.COMPLETED
        ));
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

    private List<UUID> appliedVoucherIds(UUID checkoutId) {
        return checkoutVoucherRepository.findAllByCheckoutGroupId(checkoutId)
                .stream().map(CheckoutVoucher::getVoucherId).toList();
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

    private AppException invalidState() { return new AppException(ErrorCode.INVALID_ORDER_STATE); }
    private record LockedOrder(CheckoutGroup checkout, Order order, Payment payment) {}
}
