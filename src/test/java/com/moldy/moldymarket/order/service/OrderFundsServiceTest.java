package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.wallet.repository.EscrowHoldRepository;
import com.moldy.moldymarket.wallet.service.WalletService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderFundsServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private OrderFundsRepository fundsRepository;

    @Mock
    private EscrowHoldRepository escrowHoldRepository;

    @Mock
    private StoreRepository storeRepository;

    @Mock
    private WalletService walletService;

    @InjectMocks
    private OrderFundsService orderFundsService;

    @Test
    void releaseIfDue_creditsStoreOwnerWallet_evenWhenOrderHasLegacyStaffSellerId() {
        UUID orderId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Instant now = Instant.now();

        Order order = Order.builder()
                .buyerId(UUID.randomUUID())
                .sellerId(staffId)
                .storeId(storeId)
                .orderCode("ORD-10001")
                .totalAmount(BigDecimal.valueOf(1_500_000))
                .build();
        ReflectionTestUtils.setField(order, "id", orderId);
        order.setStatus(OrderStatus.COMPLETED);
        order.setReturnDeadline(now.minusSeconds(60));

        OrderFunds funds = new OrderFunds(orderId, BigDecimal.valueOf(1_500_000), now.minusSeconds(86_400));
        Store store = new Store(ownerId, "Vintage Shop", "desc", "123 Le Loi");
        ReflectionTestUtils.setField(store, "id", storeId);

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findById(orderId)).thenReturn(Optional.of(funds));
        when(storeRepository.findById(storeId)).thenReturn(Optional.of(store));

        orderFundsService.releaseIfDue(orderId, now);

        assertThat(funds.getState()).isEqualTo(OrderFunds.State.CAPTURED);
        verify(walletService).creditSellerPayout(
                ownerId, orderId, "ORD-10001", BigDecimal.valueOf(1_500_000));
    }

    @Test
    void releaseIfDue_creditsPersonalSellerWallet_whenOrderDoesNotBelongToStore() {
        UUID orderId = UUID.randomUUID();
        UUID personalSellerId = UUID.randomUUID();
        Instant now = Instant.now();

        Order order = Order.builder()
                .buyerId(UUID.randomUUID())
                .sellerId(personalSellerId)
                .storeId(null)
                .orderCode("ORD-10002")
                .totalAmount(BigDecimal.valueOf(500_000))
                .build();
        ReflectionTestUtils.setField(order, "id", orderId);
        order.setStatus(OrderStatus.COMPLETED);
        order.setReturnDeadline(now.minusSeconds(60));

        OrderFunds funds = new OrderFunds(orderId, BigDecimal.valueOf(500_000), now.minusSeconds(86_400));

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findById(orderId)).thenReturn(Optional.of(funds));

        orderFundsService.releaseIfDue(orderId, now);

        assertThat(funds.getState()).isEqualTo(OrderFunds.State.CAPTURED);
        verify(walletService).creditSellerPayout(
                personalSellerId, orderId, "ORD-10002", BigDecimal.valueOf(500_000));
        verifyNoInteractions(storeRepository);
    }

    @Test
    void refundCancelledOrder_creditsBuyerWalletAndMarksOrderAndFundsRefunded() {
        UUID orderId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        Instant now = Instant.now();

        Order order = Order.builder()
                .buyerId(buyerId)
                .sellerId(UUID.randomUUID())
                .orderCode("ORD-10003")
                .totalAmount(BigDecimal.valueOf(900_000))
                .build();
        ReflectionTestUtils.setField(order, "id", orderId);
        order.setStatus(OrderStatus.SHIPPING);
        order.setPaidAt(now.minusSeconds(3600));

        OrderFunds funds = new OrderFunds(orderId, BigDecimal.valueOf(900_000), order.getPaidAt());

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findById(orderId)).thenReturn(Optional.of(funds));

        orderFundsService.refundCancelledOrder(orderId);

        assertThat(funds.getState()).isEqualTo(OrderFunds.State.REFUNDED);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(order.getCancelledAt()).isNotNull();
        verify(walletService).creditOrderAdminRefund(
                buyerId, orderId, "ORD-10003", BigDecimal.valueOf(900_000));
    }
}
