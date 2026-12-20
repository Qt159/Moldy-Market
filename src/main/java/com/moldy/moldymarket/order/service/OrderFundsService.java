package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.entity.OrderFunds.State;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.wallet.repository.EscrowHoldRepository;
import com.moldy.moldymarket.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderFundsService {
    private final OrderRepository orderRepository;
    private final OrderFundsRepository fundsRepository;
    private final EscrowHoldRepository escrowHoldRepository;
    private final StoreRepository storeRepository;
    private final WalletService walletService;

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCollectedPayment(Order order) {
        Order lockedOrder = lockOrder(order.getId());
        if (lockedOrder.getPaidAt() == null) {
            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }
        if (fundsRepository.existsById(order.getId())) return;
        if (escrowHoldRepository.existsByOrderIdIgnoreCase(order.getId().toString())) {
            throw new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        }
        fundsRepository.save(new OrderFunds(order.getId(), order.getTotalAmount(), order.getPaidAt()));
    }

    @Transactional
    public void releaseIfDue(UUID orderId, Instant cutoff) {
        Order order = lockOrder(orderId);
        if (order.getStatus() != OrderStatus.COMPLETED || order.getReturnDeadline() == null
                || order.getReturnDeadline().isAfter(cutoff)) return;

        OrderFunds funds = fundsRepository.findById(orderId).orElse(null);
        if (funds == null || funds.getState() != State.HELD) return;

        funds.capture(Instant.now());
        UUID payoutRecipientId = order.getStoreId() == null
                ? order.getSellerId()
                : storeRepository.findById(order.getStoreId())
                        .map(Store::getOwnerId)
                        .orElse(order.getSellerId());
        walletService.creditSellerPayout(
                payoutRecipientId, orderId, order.getOrderCode(), funds.getSellerPayoutAmount());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refundDisputedOrder(UUID orderId) {
        Order order = lockOrder(orderId);
        if (order.getStatus() != OrderStatus.DISPUTED) {
            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }
        OrderFunds funds = fundsRepository.findById(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED));
        Instant now = Instant.now();
        funds.refund(now);
        walletService.creditDisputeRefund(
                order.getBuyerId(), orderId, order.getOrderCode(), funds.getBuyerPaidAmount());
        order.setStatus(OrderStatus.REFUNDED);
        order.setUpdatedAt(now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refundCancelledOrder(UUID orderId) {
        Order order = lockOrder(orderId);
        if (order.getPaidAt() == null
                || (order.getStatus() != OrderStatus.CONFIRMED
                && order.getStatus() != OrderStatus.SHIPPING
                && order.getStatus() != OrderStatus.DELIVERED)) {
            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }
        OrderFunds funds = fundsRepository.findById(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED));
        Instant now = Instant.now();
        funds.refund(now);
        walletService.creditOrderAdminRefund(
                order.getBuyerId(), orderId, order.getOrderCode(), funds.getBuyerPaidAmount());
        order.setStatus(OrderStatus.REFUNDED);
        order.setCancelledAt(now);
        order.setUpdatedAt(now);
    }

    private Order lockOrder(UUID orderId) {
        return orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));
    }
}
