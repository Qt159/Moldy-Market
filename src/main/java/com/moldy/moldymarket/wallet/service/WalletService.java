package com.moldy.moldymarket.wallet.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.wallet.dto.response.WalletResponse;
import com.moldy.moldymarket.wallet.dto.response.WalletTransactionResponse;
import com.moldy.moldymarket.wallet.entity.TransferEvidence;
import com.moldy.moldymarket.wallet.entity.Wallet;
import com.moldy.moldymarket.wallet.entity.WalletTransaction;
import com.moldy.moldymarket.wallet.enums.TransactionType;
import com.moldy.moldymarket.wallet.mapper.WalletMapper;
import com.moldy.moldymarket.wallet.repository.WalletRepository;
import com.moldy.moldymarket.wallet.repository.WalletTransactionRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class WalletService {
    WalletRepository walletRepository;
    WalletTransactionRepository walletTransactionRepository;
    OrderFundsRepository orderFundsRepository;
    WalletMapper walletMapper;
    TransferEvidenceService transferEvidenceService;
    CurrentUser currentUser;
    ConcurrentHashMap<UUID, Object> walletInitLocks = new ConcurrentHashMap<>();

    private static final String SELLER_CANCEL_REFUND_REFERENCE =
            "SELLER_CANCEL_REFUND";

    private static final String SELLER_CANCEL_REFUND_KEY_PREFIX =
            "seller-cancel-refund:";

    private static final String DISPUTE_REFUND_KEY_PREFIX =
            "dispute-refund:";

    //Whenever users are created, their wallet is also created
    public void createWalletForUser(UUID userId){
        if(walletRepository.findByUserId(userId).isPresent())
            throw new AppException(ErrorCode.WALLET_EXISTED);

        Wallet wallet = new Wallet();
        wallet.setUserId(userId);
        try{
            walletMapper.toWalletResponse(walletRepository.save(wallet));
        }catch (DataIntegrityViolationException ex){
            throw new AppException(ErrorCode.WALLET_EXISTED);
        }
    }

    @Transactional
    public WalletResponse getMyWallet() {
        UUID userId = currentUser.findCurrentUser().getId();
        return toWalletResponse(getOrCreateWallet(userId));
    }

    @Transactional
    public WalletResponse getWalletByUserId(UUID userId){
        UUID callerId = currentUser.findCurrentUser().getId();
        if (!callerId.equals(userId) && !currentUser.hasRole("ADMIN")) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        Wallet wallet = callerId.equals(userId)
                ? getOrCreateWallet(userId)
                : walletRepository.findByUserId(userId)
                    .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));
        return toWalletResponse(wallet);
    }

    private WalletResponse toWalletResponse(Wallet wallet) {
        WalletResponse mapped = walletMapper.toWalletResponse(wallet);
        if (mapped == null) {
            return null;
        }
        BigDecimal heldBalance = orderFundsRepository.sumSellerAmountByState(
                wallet.getUserId(), OrderFunds.State.HELD);
        return new WalletResponse(
                mapped.userId(),
                mapped.availableBalance(),
                heldBalance != null ? heldBalance : BigDecimal.ZERO,
                mapped.pendingWithdrawBalance(),
                mapped.status()
        );
    }

    @Transactional
    public List<WalletTransactionResponse> getMyTransactions() {
        UUID userId = currentUser.findCurrentUser().getId();
        Wallet wallet = getOrCreateWallet(userId);
        List<WalletTransaction> txs = walletTransactionRepository.findAllByWalletIdOrderByCreatedAtDesc(wallet.getId());
        var evidence = transferEvidenceService.findForTransactions(txs);
        return txs.stream()
                .map(tx -> WalletTransactionResponse.from(tx).withEvidence(evidence.get(
                        TransferEvidenceService.key(tx.getReferenceType(), tx.getReferenceId())
                ))).toList();
    }

    @Transactional
    public void creditDisputeRefund(UUID buyerId, UUID orderId, String orderCode, BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        String idempotencyKey = "dispute-refund:" + orderId;
        if (walletTransactionRepository.existsByIdempotencyKey(idempotencyKey)) {
            return;
        }
        getOrCreateWallet(buyerId);
        Wallet wallet = walletRepository.findByUserIdForUpdate(buyerId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));
        wallet.setAvailableBalance(wallet.getAvailableBalance().add(amount));
        walletRepository.save(wallet);

        String label = orderCode != null && !orderCode.isBlank() ? orderCode : orderId.toString();
        WalletTransaction tx = WalletTransaction.create(
                wallet,
                TransactionType.REFUND,
                amount,
                "DISPUTE_REFUND",
                orderId.toString(),
                idempotencyKey,
                "Dispute refund for order " + label
        );
        walletTransactionRepository.save(tx);
    }

    @Transactional
    public void creditOrderAdminRefund(UUID buyerId, UUID orderId, String orderCode, BigDecimal amount) {
        if (buyerId == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        String idempotencyKey = "admin-order-refund:" + orderId;
        if (walletTransactionRepository.existsByIdempotencyKey(idempotencyKey)) {
            return;
        }

        getOrCreateWallet(buyerId);
        Wallet wallet = walletRepository.findByUserIdForUpdate(buyerId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));
        wallet.setAvailableBalance(wallet.getAvailableBalance().add(amount));
        walletRepository.save(wallet);

        String label = orderCode != null && !orderCode.isBlank() ? orderCode : orderId.toString();
        WalletTransaction tx = WalletTransaction.create(
                wallet,
                TransactionType.REFUND,
                amount,
                "ADMIN_ORDER_REFUND",
                orderId.toString(),
                idempotencyKey,
                "Admin cancellation refund for order " + label
        );
        walletTransactionRepository.save(tx);
    }

    @Transactional
    public void creditPaymentTransactionRefund(
            UUID buyerId, UUID transactionId, String paymentCode, BigDecimal amount) {
        if (buyerId == null || transactionId == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        String idempotencyKey = "payment-tx-refund:" + transactionId;
        if (walletTransactionRepository.existsByIdempotencyKey(idempotencyKey)) {
            return;
        }

        getOrCreateWallet(buyerId);
        Wallet wallet = walletRepository.findByUserIdForUpdate(buyerId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));
        wallet.setAvailableBalance(wallet.getAvailableBalance().add(amount));
        walletRepository.save(wallet);

        String label = paymentCode != null && !paymentCode.isBlank() ? paymentCode : transactionId.toString();
        WalletTransaction tx = WalletTransaction.create(
                wallet,
                TransactionType.REFUND,
                amount,
                "PAYMENT_TX_REFUND",
                transactionId.toString(),
                idempotencyKey,
                "Reconciliation refund for bank transfer " + label
        );
        walletTransactionRepository.save(tx);
    }

    @Transactional
    public void creditSellerPayout(UUID sellerId, UUID orderId, String orderCode, BigDecimal amount) {
        if (sellerId == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        String idempotencyKey = "order-payout:" + orderId;

        if (walletTransactionRepository.existsByIdempotencyKey(idempotencyKey)) {
            return;
        }

        getOrCreateWallet(sellerId);
        Wallet wallet = walletRepository.findByUserIdForUpdate(sellerId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));

        wallet.setAvailableBalance(wallet.getAvailableBalance().add(amount));
        walletRepository.save(wallet);

        String label = orderCode != null && !orderCode.isBlank() ? orderCode : orderId.toString();
        WalletTransaction tx = WalletTransaction.create(
                wallet,
                TransactionType.CAPTURE,
                amount,
                "ORDER_PAYOUT",
                orderId.toString(),
                idempotencyKey,
                "Seller payout for order " + label
        );
        walletTransactionRepository.save(tx);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void creditSellerCancellationRefund(
            UUID buyerId,
            UUID orderId,
            String orderCode,
            BigDecimal amount
    ) {
        // 1. Validate required financial information.
        if (buyerId == null
                || orderId == null
                || amount == null
                || amount.signum() <= 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        // 2. Generate a deterministic idempotency key.
        String idempotencyKey =
                SELLER_CANCEL_REFUND_KEY_PREFIX + orderId;

        // 3. Lock the buyer's wallet before modifying the balance.
        Wallet wallet = walletRepository
                .findByUserIdForUpdate(buyerId)
                .orElseGet(() -> {
                    getOrCreateWallet(buyerId);

                    return walletRepository
                            .findByUserIdForUpdate(buyerId)
                            .orElseThrow(() -> new AppException(
                                    ErrorCode.WALLET_NOT_EXISTED
                            ));
                });

        // 4. Prevent refunding an order already refunded by dispute.
        String disputeRefundKey =
                DISPUTE_REFUND_KEY_PREFIX + orderId;

        if (walletTransactionRepository
                .existsByIdempotencyKey(disputeRefundKey)) {
            throw new AppException(
                    ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
            );
        }

        // 5. Check for an existing cancellation refund.
        var existingTransaction =
                walletTransactionRepository.findByIdempotencyKey(
                        idempotencyKey
                );

        if (existingTransaction.isPresent()) {
            validateExistingCancellationRefund(
                    existingTransaction.get(),
                    wallet,
                    orderId,
                    amount
            );

            // A valid retry must not credit the wallet twice.
            return;
        }

        // 6. Credit the buyer's available balance.
        BigDecimal updatedBalance =
                wallet.getAvailableBalance().add(amount);

        wallet.setAvailableBalance(updatedBalance);

        walletRepository.save(wallet);

        // 7. Create a readable transaction description.
        String label = orderCode != null && !orderCode.isBlank()
                ? orderCode
                : orderId.toString();

        // 8. Record the refund transaction.
        WalletTransaction transaction = WalletTransaction.create(
                wallet,
                TransactionType.REFUND,
                amount,
                SELLER_CANCEL_REFUND_REFERENCE,
                orderId.toString(),
                idempotencyKey,
                "Refund for seller-cancelled order " + label
        );

        walletTransactionRepository.save(transaction);
    }

    private void validateExistingCancellationRefund(
            WalletTransaction transaction,
            Wallet wallet,
            UUID orderId,
            BigDecimal amount
    ) {
        boolean sameWallet = Objects.equals(
                transaction.getWalletId(),
                wallet.getId()
        );

        boolean sameOrder = Objects.equals(
                transaction.getReferenceId(),
                orderId.toString()
        );

        boolean sameReferenceType =
                SELLER_CANCEL_REFUND_REFERENCE.equals(
                        transaction.getReferenceType()
                );

        boolean sameTransactionType =
                transaction.getTransactionType()
                        == TransactionType.REFUND;

        boolean sameAmount =
                transaction.getAmount() != null
                        && transaction.getAmount()
                        .compareTo(amount) == 0;

        if (!sameWallet
                || !sameOrder
                || !sameReferenceType
                || !sameTransactionType
                || !sameAmount) {
            throw new AppException(
                    ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
            );
        }
    }

    private Wallet getOrCreateWallet(UUID userId) {
        var existing = walletRepository.findFirstByUserIdOrderByIdAsc(userId);
        if (existing.isPresent()) {
            return existing.get();
        }
        Object lock = walletInitLocks.computeIfAbsent(userId, ignored -> new Object());
        synchronized (lock) {
            return walletRepository.findFirstByUserIdOrderByIdAsc(userId).orElseGet(() -> {
                Wallet wallet = new Wallet();
                wallet.setUserId(userId);
                try {
                    return walletRepository.saveAndFlush(wallet);
                } catch (DataIntegrityViolationException ex) {
                    return walletRepository.findFirstByUserIdOrderByIdAsc(userId)
                            .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_EXISTED));
                }
            });
        }
    }
}
