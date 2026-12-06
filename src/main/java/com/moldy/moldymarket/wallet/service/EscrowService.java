package com.moldy.moldymarket.wallet.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.wallet.dto.request.EscrowHoldRequest;
import com.moldy.moldymarket.wallet.dto.response.EscrowHoldResponse;
import com.moldy.moldymarket.wallet.entity.EscrowHold;
import com.moldy.moldymarket.wallet.entity.Wallet;
import com.moldy.moldymarket.wallet.entity.WalletTransaction;
import com.moldy.moldymarket.wallet.event.EscrowNotificationEvent;
import com.moldy.moldymarket.wallet.enums.DisputeOutcome;
import com.moldy.moldymarket.wallet.enums.EscrowStatus;
import com.moldy.moldymarket.wallet.enums.TransactionType;
import com.moldy.moldymarket.wallet.mapper.EscrowMapper;
import com.moldy.moldymarket.wallet.repository.EscrowHoldRepository;
import com.moldy.moldymarket.wallet.repository.WalletRepository;
import com.moldy.moldymarket.wallet.repository.WalletTransactionRepository;
import org.springframework.transaction.annotation.Transactional;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class EscrowService {
    WalletRepository walletRepository;
    EscrowHoldRepository escrowHoldRepository;
    WalletTransactionRepository transactionRepository;
    EscrowMapper escrowMapper;
    ApplicationEventPublisher events;
    OrderRepository orderRepository;
    OrderFundsRepository orderFundsRepository;

    @Transactional(timeout = 30)
    public EscrowHoldResponse hold(EscrowHoldRequest request) {
        UUID orderId = lockMarketplaceOrder(request.orderId());
        if (orderId != null) throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        if (request.amount() == null || request.amount().signum() <= 0
                || request.fee() == null || request.fee().signum() < 0
                || request.fee().compareTo(request.amount()) > 0
                || request.amount().stripTrailingZeros().scale() > 2
                || request.fee().stripTrailingZeros().scale() > 2) {
            throw new AppException(ErrorCode.WALLET_INVALID_AMOUNT);
        }
        if (request.buyerId() == null || request.sellerId() == null || request.buyerId().equals(request.sellerId())) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        return escrowMapper.toEscrowHoldResponse(escrowHoldRepository.findByOrderId(request.orderId())
                .orElseGet(() -> doHold(request)));
    }

    private EscrowHold doHold(EscrowHoldRequest request) {
        Wallet buyerWallet = walletRepository.findByUserIdForUpdate(request.buyerId())
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));
        Wallet sellerWallet = walletRepository.findByUserId(request.sellerId())
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));

        if (buyerWallet.getAvailableBalance().compareTo(request.amount()) < 0) {
            throw new AppException(ErrorCode.INSUFFICIENT_BALANCE);
        }

        buyerWallet.setAvailableBalance(buyerWallet.getAvailableBalance().subtract(request.amount()));
        buyerWallet.setHeldBalance(buyerWallet.getHeldBalance().add(request.amount()));
        walletRepository.save(buyerWallet);

        transactionRepository.save(WalletTransaction.create(
                buyerWallet, TransactionType.HOLD, request.amount(), "ORDER", request.orderId(),
                "hold:" + request.orderId(), "Holding for order " + request.orderId()
        ));

        EscrowHold hold = new EscrowHold();
        hold.setOrderId(request.orderId());
        hold.setBuyerWalletId(buyerWallet.getId());
        hold.setSellerWalletId(sellerWallet.getId());
        hold.setAmount(request.amount());
        hold.setFeeAmount(request.fee());
        hold.setStatus(EscrowStatus.HELD);

        return escrowHoldRepository.save(hold);
    }

    @Transactional(timeout = 30)
    public EscrowHoldResponse capture(String orderId) {
        EscrowHold hold = getHoldForUpdate(orderId);
        requireStatus(hold, EscrowStatus.HELD);

        applyCapture(hold);
        hold.setStatus(EscrowStatus.CAPTURED);
        hold.setResolvedAt(java.time.Instant.now());
        EscrowHold saved = escrowHoldRepository.save(hold);
        publishSettlement(saved, EscrowNotificationEvent.Action.SELLER_PAID, null);
        return escrowMapper.toEscrowHoldResponse(saved);
    }

    @Transactional(timeout = 30)
    public EscrowHoldResponse release(String orderId) {
        EscrowHold hold = getHoldForUpdate(orderId);
        requireStatus(hold, EscrowStatus.HELD);

        applyRelease(hold);
        hold.setStatus(EscrowStatus.RELEASED);
        hold.setResolvedAt(java.time.Instant.now());
        EscrowHold saved = escrowHoldRepository.save(hold);
        publishSettlement(saved, EscrowNotificationEvent.Action.BUYER_REFUNDED, null);
        return escrowMapper.toEscrowHoldResponse(saved);
    }

    @Transactional(timeout = 30)
    public EscrowHold openDispute(String orderId) {
        EscrowHold hold = getHoldForUpdate(orderId);
        requireStatus(hold, EscrowStatus.HELD);

        hold.setStatus(EscrowStatus.DISPUTED);
        EscrowHold saved = escrowHoldRepository.save(hold);
        publishSettlement(saved, EscrowNotificationEvent.Action.DISPUTE_OPENED, null);
        return saved;
    }

    @Transactional(timeout = 30)
    public EscrowHold resolveDispute(String orderId, DisputeOutcome outcome) {
        if (outcome == null) {
            throw new IllegalArgumentException("Dispute outcome is required");
        }
        EscrowHold hold = getHoldForUpdate(orderId);
        requireStatus(hold, EscrowStatus.DISPUTED);

        hold.setStatus(EscrowStatus.HELD);

        if (outcome == DisputeOutcome.PAY_SELLER) {
            applyCapture(hold);
            hold.setStatus(EscrowStatus.CAPTURED);
        } else {
            applyRelease(hold);
            hold.setStatus(EscrowStatus.RELEASED);
        }

        hold.setResolvedAt(java.time.Instant.now());
        EscrowHold saved = escrowHoldRepository.save(hold);
        publishSettlement(saved, EscrowNotificationEvent.Action.DISPUTE_RESOLVED, outcome);
        return saved;
    }

    private void publishSettlement(
            EscrowHold hold,
            EscrowNotificationEvent.Action action,
            DisputeOutcome outcome) {
        Wallet buyer = walletRepository.findById(hold.getBuyerWalletId())
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));
        Wallet seller = walletRepository.findById(hold.getSellerWalletId())
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));
        events.publishEvent(new EscrowNotificationEvent(
                hold.getOrderId(), buyer.getUserId(), seller.getUserId(), action, outcome));
    }


    private EscrowHold getHoldForUpdate(String orderId) {
        UUID marketplaceOrderId = lockMarketplaceOrder(orderId);
        if (marketplaceOrderId != null && orderFundsRepository.existsById(marketplaceOrderId)) {
            throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        }
        return escrowHoldRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ESCROW_NOT_FOUND));
    }

    private UUID lockMarketplaceOrder(String orderId) {
        if (orderId == null) return null;
        UUID id;
        try {
            id = UUID.fromString(orderId.strip());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        return orderRepository.findByIdForUpdate(id).isPresent() ? id : null;
    }

    private void requireStatus(EscrowHold hold, EscrowStatus expected) {
        if (hold.getStatus() != expected) {
            throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        }
    }

    private void applyCapture(EscrowHold hold) {
        Long firstId = Math.min(hold.getBuyerWalletId(), hold.getSellerWalletId());
        Long secondId = Math.max(hold.getBuyerWalletId(), hold.getSellerWalletId());

        Wallet firstLocked = walletRepository.findByIdForUpdate(firstId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));
        Wallet secondLocked = walletRepository.findByIdForUpdate(secondId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));

        Wallet buyerWallet = firstId.equals(hold.getBuyerWalletId()) ? firstLocked : secondLocked;
        Wallet sellerWallet = firstId.equals(hold.getSellerWalletId()) ? firstLocked : secondLocked;

        BigDecimal amount = hold.getAmount();
        BigDecimal fee = hold.getFeeAmount();
        BigDecimal netToSeller = amount.subtract(fee);

        buyerWallet.setHeldBalance(buyerWallet.getHeldBalance().subtract(amount));
        sellerWallet.setAvailableBalance(sellerWallet.getAvailableBalance().add(netToSeller));

        walletRepository.save(buyerWallet);
        walletRepository.save(sellerWallet);

        transactionRepository.save(WalletTransaction.create(
                buyerWallet, TransactionType.CAPTURE, amount, "ORDER", hold.getOrderId(),
                "capture-buyer:" + hold.getOrderId(), "Paid for seller"
        ));

        transactionRepository.save(WalletTransaction.create(
                sellerWallet, TransactionType.CAPTURE, netToSeller, "ORDER", hold.getOrderId(),
                "capture-seller:" + hold.getOrderId(), "Received from order " + hold.getOrderId()
        ));

        if (fee.compareTo(BigDecimal.ZERO) > 0) {
            transactionRepository.save(WalletTransaction.create(
                    sellerWallet, TransactionType.FEE, fee, "ORDER", hold.getOrderId(),
                    "fee:" + hold.getOrderId(), "Fee platform"
            ));
        }

        hold.setCapturedAmount(amount);
    }

    private void applyRelease(EscrowHold hold) {
        BigDecimal amount = hold.getAmount();

        Wallet buyerWallet = walletRepository.findByIdForUpdate(hold.getBuyerWalletId())
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));

        buyerWallet.setHeldBalance(buyerWallet.getHeldBalance().subtract(amount));
        buyerWallet.setAvailableBalance(buyerWallet.getAvailableBalance().add(amount));
        walletRepository.save(buyerWallet);

        transactionRepository.save(WalletTransaction.create(
                buyerWallet, TransactionType.RELEASE, amount, "ORDER", hold.getOrderId(),
                "release:" + hold.getOrderId(), "Return money for order " + hold.getOrderId()
        ));

        hold.setReleasedAmount(amount);
    }
}
