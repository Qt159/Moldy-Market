package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.adminaudit.AdminAuditEntry.Action;
import com.moldy.moldymarket.adminaudit.AdminAuditService;
import com.moldy.moldymarket.cart.service.CartService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderItem;
import com.moldy.moldymarket.order.enums.*;
import com.moldy.moldymarket.order.event.OrderStatusChangedEvent;
import com.moldy.moldymarket.order.mapper.OrderResponseAssembler;
import com.moldy.moldymarket.order.repository.*;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.enums.*;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.product.entity.*;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.offer.repository.OfferRepository;
import com.moldy.moldymarket.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderLifecycleTest {
    @Mock OrderRepository orders;
    @Mock CheckoutGroupRepository checkouts;
    @Mock CheckoutVoucherRepository checkoutVouchers;
    @Mock PaymentRepository payments;
    @Mock ProductRepository products;
    @Mock StoreAccessGuard storeAccess;
    @Mock OfferRepository offerRepository;
    @Mock CurrentUser currentUser;
    @Mock OrderResponseAssembler mapper;
    @Mock CartService carts;
    @Mock ApplicationEventPublisher applicationEventPublisher;
    @Mock AdminAuditService audit;
    @Mock OrderFundsService orderFundsService;
    @Mock com.moldy.moldymarket.voucher.service.VoucherService voucherService;
    @Spy SellerConfirmationPolicy policy = new SellerConfirmationPolicy(24);
    @InjectMocks OrderService service;
    UUID checkoutId=UUID.randomUUID(), orderId=UUID.randomUUID(), buyerId=UUID.randomUUID(),
            productId=UUID.randomUUID(), ownerId=UUID.randomUUID(), storeId=UUID.randomUUID();
    CheckoutGroup checkout;
    Order order;
    Payment payment;
    Product product;
    User user;
    @Test void pendingPersonalSalesUseCurrentSellerAndOneBasedPage() {
        var page = org.springframework.data.domain.PageRequest.of(1, 20,
                org.springframework.data.domain.Sort.by("createdAt", "id"));
        when(orders.findBySellerIdAndStoreIdIsNullAndStatus(buyerId, OrderStatus.PENDING_CONFIRMED, page))
                .thenReturn(org.springframework.data.domain.Page.empty(page));
        var result = service.getPendingPersonalSales(2);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.content()).isEmpty();
        verify(orders).findBySellerIdAndStoreIdIsNullAndStatus(buyerId, OrderStatus.PENDING_CONFIRMED, page);
        assertThatThrownBy(() -> service.getPendingPersonalSales(0)).isInstanceOf(AppException.class);
    }

    @BeforeEach void setup() {
        user=new User(); user.setId(buyerId);
        checkout=CheckoutGroup.builder().buyerId(buyerId).totalAmount(BigDecimal.TEN).build();
        checkout.setStatus(CheckoutGroupStatus.PAY_ON_DELIVERY);
        ReflectionTestUtils.setField(checkout,"id",checkoutId);
        order=order(orderId,productId,BigDecimal.TEN,OrderStatus.PENDING_CONFIRMED);
        payment=Payment.builder().checkoutGroupId(checkoutId).payerId(buyerId).amount(BigDecimal.TEN).method(PaymentMethod.COD).build();
        product=product(); product.reserveForCheckout(checkoutId,null,Instant.now());
        lenient().when(currentUser.findCurrentUser()).thenReturn(user);
        lenient().when(orders.findCheckoutGroupIdByOrderId(orderId)).thenReturn(Optional.of(checkoutId));
        lenient().when(checkouts.findByIdForUpdate(checkoutId)).thenReturn(Optional.of(checkout));
        lenient().when(payments.findByCheckoutGroupIdForUpdate(checkoutId)).thenReturn(Optional.of(payment));
        lenient().when(products.findByIdForUpdate(productId)).thenReturn(Optional.of(product));
    }
    @Test void deadlineReleasesOnlyOverdueCodOnceAndRejectsLateConfirmation() {
        var start = Instant.now().minusSeconds(86401);
        order.setCreatedAt(start);
        user.setId(ownerId);
        when(storeAccess.hasStorePermission(storeId, ownerId, PermissionConstants.ORDER_PROCESS)).thenReturn(true);
        service.expireSellerConfirmation(orderId, start.plusSeconds(86399));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
        assertThatThrownBy(() -> service.confirmOrder(orderId)).isInstanceOf(AppException.class);
        service.expireSellerConfirmation(orderId, start.plusSeconds(86400));
        service.expireSellerConfirmation(orderId, start.plusSeconds(86401));
        assertThat(order.getCancelledBy()).isEqualTo(CancelledBy.SYSTEM);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(checkout.getTotalAmount()).isZero();
        verify(applicationEventPublisher).publishEvent(any(OrderStatusChangedEvent.class));
        verifyNoInteractions(orderFundsService);
    }

    @Test void timeoutNeverCancelsUnpaidQrOrAlreadyConfirmedOrder() {
        var now = Instant.now();
        order.setCreatedAt(now.minusSeconds(200000));
        payment.setMethod(PaymentMethod.ONLINE_BANKING);
        service.expireSellerConfirmation(orderId, now);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
        order.setPaidAt(now.minusSeconds(10));
        service.expireSellerConfirmation(orderId, now);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
        order.setStatus(OrderStatus.CONFIRMED);
        service.expireSellerConfirmation(orderId, now.plusSeconds(90000));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        verifyNoInteractions(orderFundsService, applicationEventPublisher);
    }

    @Test void storeOwnerCanConfirmAListingPostedByStaff() {
        user.setId(ownerId);
        when(storeAccess.hasStorePermission(storeId, ownerId, PermissionConstants.ORDER_PROCESS)).thenReturn(true);
        service.confirmOrder(orderId);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(order.getConfirmedAt()).isNotNull();
        verifyNoInteractions(carts);
    }
    @Test
    void lockingSellerCancelsTheirPendingConfirmationCodOrdersAndReleasesTheHold() {
        var adminId = UUID.randomUUID();
        checkout.setVoucherId(UUID.randomUUID());
        when(orders.findPendingConfirmedIdsOfSeller(ownerId)).thenReturn(List.of(orderId));

        int n = service.cancelPendingConfirmedOrdersOfSeller(ownerId, adminId);

        assertThat(n).isEqualTo(1);
        verify(voucherService).restoreCancelledRedemptions(checkoutId, storeId, true);
        verify(offerRepository).findAllByCheckoutGroupIdAndProductIdIn(checkoutId, List.of(productId));
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(product.getReservedCheckoutId()).isNull();
        assertThat(checkout.getStatus()).isEqualTo(CheckoutGroupStatus.CANCELLED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        verify(applicationEventPublisher).publishEvent(new OrderStatusChangedEvent(
                orderId,
                buyerId,
                order.getSellerId(),
                adminId,
                OrderStatus.PENDING_CONFIRMED,
                OrderStatus.CANCELLED));
    }

    @Test
    void lockingSellerKeepsOrdersAlreadyConfirmed() {
        order.setStatus(OrderStatus.CONFIRMED);
        when(orders.findPendingConfirmedIdsOfSeller(ownerId)).thenReturn(List.of(orderId));

        int n = service.cancelPendingConfirmedOrdersOfSeller(ownerId, UUID.randomUUID());

        assertThat(n).isZero();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        verifyNoInteractions(applicationEventPublisher);
    }

    @Test
    void lockingSellerNeverCancelsOnlineBankingOrders() {
        payment.setMethod(PaymentMethod.ONLINE_BANKING);
        when(orders.findPendingConfirmedIdsOfSeller(ownerId)).thenReturn(List.of(orderId));

        assertThat(service.cancelPendingConfirmedOrdersOfSeller(ownerId, UUID.randomUUID())).isZero();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
    }
    @Test void listingStaffCannotConfirmInsteadOfTheStoreOwner() {
        user.setId(order.getSellerId());
        assertThatThrownBy(()->service.confirmOrder(orderId)).isInstanceOf(RuntimeException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
    }
    @Test void shippingRequiresConfirmationAndDeliveryRequiresShipping() {
        assertThatThrownBy(()->service.startShipping(orderId)).isInstanceOf(RuntimeException.class);
        order.setStatus(OrderStatus.CONFIRMED);
        service.startShipping(orderId);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.SHIPPING);
        assertThat(order.getShippedAt()).isNotNull();
        service.markDelivered(orderId);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(order.getDeliveredAt()).isNotNull();
        verify(applicationEventPublisher, times(2)).publishEvent(any(OrderStatusChangedEvent.class));
        verifyNoInteractions(carts);
    }
    @Test void onlineBankingDeliveryWaitsForBuyerToStartReturnDeadline() {
        payment.setMethod(PaymentMethod.ONLINE_BANKING);
        payment.setStatus(PaymentStatus.SUCCESSFUL);
        order.setPaidAt(Instant.now());
        order.setStatus(OrderStatus.SHIPPING);
        var adminId = UUID.randomUUID();
        user.setId(adminId);
        service.markDelivered(orderId);
        user.setId(buyerId);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(order.getDeliveredAt()).isNotNull();
        assertThat(order.getReturnDeadline()).isNull();
        verify(applicationEventPublisher).publishEvent(new OrderStatusChangedEvent(
                orderId, buyerId, order.getSellerId(), adminId, OrderStatus.SHIPPING, OrderStatus.DELIVERED));

        service.confirmReceivedByBuyer(orderId);
        service.confirmReceivedByBuyer(orderId);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(order.getCompletedAt()).isNotNull();
        assertThat(order.getReturnDeadline()).isEqualTo(order.getCompletedAt().plusSeconds(7 * 24 * 3600));
        verify(applicationEventPublisher).publishEvent(new OrderStatusChangedEvent(
                orderId, buyerId, order.getSellerId(), buyerId, OrderStatus.DELIVERED, OrderStatus.COMPLETED));
    }
    @Test void codCollectionKeepsDeliveryStatusAndDeletesOnlyItsItems() {
        order.setStatus(OrderStatus.DELIVERED);
        service.receivedCOD(orderId);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(order.getReturnDeadline()).isNull();
        assertThat(order.getPaidAt()).isNotNull();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESSFUL);
        assertThat(payment.getPaidAt()).isEqualTo(order.getPaidAt());
        assertThat(checkout.getStatus()).isEqualTo(CheckoutGroupStatus.PAID);
        assertThat(product.getStatus()).isEqualTo(ProductStatus.SOLD);
        verify(orderFundsService).recordCollectedPayment(order);
        verify(carts).removePurchasedItems(buyerId,List.of(productId));
        verify(audit).record(Action.ORDER_COD_COLLECT, orderId, OrderStatus.DELIVERED, OrderStatus.DELIVERED);
        verifyNoInteractions(applicationEventPublisher);
    }
    @Test void repeatedCollectionCannotConsumeOrRemoveItemsAgain() {
        order.setStatus(OrderStatus.COMPLETED); order.setPaidAt(Instant.now());
        payment.setStatus(PaymentStatus.SUCCESSFUL); checkout.setStatus(CheckoutGroupStatus.PAID);
        service.receivedCOD(orderId);
        verifyNoInteractions(products,carts,audit,orderFundsService);
    }
    @Test void buyerCannotCompleteUncollectedCod() {
        order.setStatus(OrderStatus.DELIVERED);
        assertThatThrownBy(() -> service.confirmReceivedByBuyer(orderId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode",
                        com.moldy.moldymarket.common.exception.ErrorCode.INVALID_ORDER_STATE);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(order.getPaidAt()).isNull();
        verifyNoInteractions(products,carts,orderFundsService);
    }
    @Test void onlineOrderCannotBeCollectedAsCod() {
        payment.setMethod(PaymentMethod.ONLINE_BANKING); order.setStatus(OrderStatus.DELIVERED);
        assertThatThrownBy(()->service.receivedCOD(orderId)).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(carts);
    }
    @Test void partialCodCollectionKeepsTheOtherOrderAndGroupPending() {
        Order other = order(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.ONE,OrderStatus.PENDING_CONFIRMED);
        order.setStatus(OrderStatus.DELIVERED);
        service.receivedCOD(orderId);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(checkout.getStatus()).isEqualTo(CheckoutGroupStatus.PAY_ON_DELIVERY);
        verify(carts).removePurchasedItems(buyerId,List.of(productId));
        service.confirmReceivedByBuyer(orderId);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(other.getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
        assertThat(other.getPaidAt()).isNull();
    }
    @Test void cancellingUncollectedCodReleasesTheHoldWithoutRemovingCartItems() {
        service.cancelOrderFromBuyer(orderId);
        verifyNoInteractions(voucherService);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(product.getReservedCheckoutId()).isNull();
        assertThat(checkout.getStatus()).isEqualTo(CheckoutGroupStatus.CANCELLED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        verifyNoInteractions(carts);
    }
    @Test void cancellingOneCodOrderAdjustsTheRemainingPayableAmount() {
        var other=order(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.ONE,OrderStatus.PENDING_CONFIRMED);
        service.cancelOrderFromBuyer(orderId);
        assertThat(other.getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
        assertThat(checkout.getStatus()).isEqualTo(CheckoutGroupStatus.PAY_ON_DELIVERY);
        assertThat(checkout.getTotalAmount()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(payment.getAmount()).isEqualByComparingTo(BigDecimal.ONE);
        verifyNoInteractions(carts);
    }
    @Test void cancellingTheLastUnpaidCodOrderAfterPartialCollectionClosesTheGroup() {
        var other=order(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.ONE,OrderStatus.COMPLETED);
        var collectedAt=Instant.now().minusSeconds(10); other.setPaidAt(collectedAt);
        service.cancelOrderFromBuyer(orderId);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESSFUL);
        assertThat(payment.getPaidAt()).isEqualTo(collectedAt);
        assertThat(payment.getAmount()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(checkout.getStatus()).isEqualTo(CheckoutGroupStatus.PAID);
    }
    @Test void shippingOrdersCannotBeCancelled() {
        order.setStatus(OrderStatus.SHIPPING);
        assertThatThrownBy(()->service.cancelOrderFromBuyer(orderId)).isInstanceOf(RuntimeException.class);
        assertThat(product.getReservedCheckoutId()).isEqualTo(checkoutId);
    }
    @Test void cancellingUnpaidBankOrderCancelsTheWholeSharedQrCheckout() {
        checkout.setStatus(CheckoutGroupStatus.PENDING_PAYMENT);
        payment.setMethod(PaymentMethod.ONLINE_BANKING); order.setStatus(OrderStatus.PENDING_PAYMENT);
        var other=order(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.ONE,OrderStatus.PENDING_PAYMENT);
        var otherProduct=product(); otherProduct.reserveForCheckout(checkoutId,null,Instant.now());
        when(products.findByIdForUpdate(other.getOrderItems().get(0).getProductId())).thenReturn(Optional.of(otherProduct));
        service.cancelOrderFromBuyer(orderId);
        assertThat(checkout.getOrders()).allMatch(o->o.getStatus()==OrderStatus.CANCELLED);
        assertThat(checkout.getStatus()).isEqualTo(CheckoutGroupStatus.CANCELLED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(product.getReservedCheckoutId()).isNull();
        assertThat(otherProduct.getReservedCheckoutId()).isNull();
        verifyNoInteractions(carts);
    }
    @Test void paidOnlineOrdersUseASeparateRefundFlowAndCannotBeCancelledHere() {
        checkout.setStatus(CheckoutGroupStatus.PAID); payment.setMethod(PaymentMethod.ONLINE_BANKING);
        payment.setStatus(PaymentStatus.SUCCESSFUL); order.setStatus(OrderStatus.CONFIRMED);
        assertThatThrownBy(()->service.cancelOrderFromBuyer(orderId)).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(products,carts);
    }
    @Test void anotherBuyerCannotCancelTheOrder() {
        user.setId(UUID.randomUUID());
        assertThatThrownBy(()->service.cancelOrderFromBuyer(orderId)).isInstanceOf(RuntimeException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
    }
    @Test void adminRefundOfPaidPendingOrderRequiresReasonAndRestoresSoldProductOnce() {
        UUID adminId = UUID.randomUUID();
        user.setId(adminId);
        checkout.setStatus(CheckoutGroupStatus.PAID);
        payment.setMethod(PaymentMethod.ONLINE_BANKING);
        payment.setStatus(PaymentStatus.SUCCESSFUL);
        payment.setPaidAt(Instant.now());
        order.setPaidAt(payment.getPaidAt());
        product.completeReservationFor(checkoutId, payment.getPaidAt());
        assertThat(product.getStatus()).isEqualTo(ProductStatus.SOLD);
        assertThatThrownBy(() -> service.cancelOrderByAdmin(orderId, "  "))
                .isInstanceOf(AppException.class);
        verifyNoInteractions(orderFundsService, products, audit);
        doAnswer(call -> {
            order.setStatus(OrderStatus.REFUNDED);
            return null;
        }).when(orderFundsService).refundPendingOrderOfLockedSeller(orderId, payment);

        service.cancelOrderByAdmin(orderId, "  Seller permanently locked  ");
        assertThatThrownBy(() -> service.cancelOrderByAdmin(orderId, "Duplicate"))
                .isInstanceOf(AppException.class);
        assertThat(order.getCancelReason()).isEqualTo("Seller permanently locked");
        assertThat(order.getCancelReasonCode()).isEqualTo(CancelReasonCode.OTHER);
        assertThat(product.getStatus()).isEqualTo(ProductStatus.ACTIVE);
        assertThat(checkout.getStatus()).isEqualTo(CheckoutGroupStatus.PAID);
        verify(products).findByIdForUpdate(productId);
        verify(orderFundsService).refundPendingOrderOfLockedSeller(orderId, payment);
        verify(offerRepository).findAllByCheckoutGroupIdAndProductIdIn(checkoutId, List.of(productId));
        verify(audit).record(Action.ORDER_ADMIN_CANCEL, orderId, OrderStatus.PENDING_CONFIRMED, OrderStatus.REFUNDED);
        verify(applicationEventPublisher).publishEvent(new OrderStatusChangedEvent(
                orderId, buyerId, order.getSellerId(), adminId, OrderStatus.PENDING_CONFIRMED, OrderStatus.REFUNDED));
    }

    @Test void adminCanCancelAndRefundPaidOnlineOrderStuckInShipping() {
        UUID adminId = UUID.randomUUID();
        user.setId(adminId);
        checkout.setStatus(CheckoutGroupStatus.PAID);
        payment.setMethod(PaymentMethod.ONLINE_BANKING);
        payment.setStatus(PaymentStatus.SUCCESSFUL);
        order.setStatus(OrderStatus.SHIPPING);
        order.setPaidAt(Instant.now().minusSeconds(3600));

        service.cancelOrderByAdmin(orderId, "Package lost in transit");

        verify(orderFundsService).refundCancelledOrder(orderId);
        assertThat(order.getCancelReason()).isEqualTo("Package lost in transit");
        verify(audit).record(Action.ORDER_ADMIN_CANCEL, orderId, OrderStatus.SHIPPING, OrderStatus.REFUNDED);
        verify(applicationEventPublisher).publishEvent(new OrderStatusChangedEvent(
                orderId, buyerId, order.getSellerId(), adminId, OrderStatus.SHIPPING, OrderStatus.REFUNDED));
    }
    @Test void adminCanCancelUnpaidCodOrderStuckInShippingAndReleaseHold() {
        UUID adminId = UUID.randomUUID();
        user.setId(adminId);
        order.setStatus(OrderStatus.SHIPPING);

        service.cancelOrderByAdmin(orderId, "Buyer unreachable");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(order.getCancelReason()).isEqualTo("Buyer unreachable");
        assertThat(product.getReservedCheckoutId()).isNull();
        assertThat(checkout.getStatus()).isEqualTo(CheckoutGroupStatus.CANCELLED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        verify(audit).record(Action.ORDER_ADMIN_CANCEL, orderId, OrderStatus.SHIPPING, OrderStatus.CANCELLED);
        verifyNoInteractions(orderFundsService);
    }
    private Order order(UUID id,UUID listingId,BigDecimal amount,OrderStatus status) {
        var value=Order.builder().buyerId(buyerId).sellerId(UUID.randomUUID()).storeId(storeId).totalAmount(amount).status(status).build();
        ReflectionTestUtils.setField(value,"id",id);
        value.addOrderItem(OrderItem.builder().productId(listingId).quantity(1).build());
        checkout.addOrder(value);
        return value;
    }
    private Product product() {
        return new Product(UUID.randomUUID(),storeId,UUID.randomUUID(),"Book","Book",BigDecimal.TEN,
                ProductCondition.USED,PricingStrategy.SELLER_SET,List.of(),Map.of());
    }
}
