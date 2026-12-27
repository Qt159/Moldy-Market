package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.wallet.entity.TransferClaim;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.order.dto.response.AdminSettlementDetailResponse;
import com.moldy.moldymarket.order.dto.response.AdminSettlementResponse;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.entity.OrderFunds.State;
import com.moldy.moldymarket.order.enums.CancelledBy;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.event.SellerSettlementCompletedEvent;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.wallet.dto.response.TransferEvidenceResponse;
import com.moldy.moldymarket.wallet.enums.EvidenceKind;
import com.moldy.moldymarket.wallet.repository.EscrowHoldRepository;
import com.moldy.moldymarket.wallet.service.TransferEvidenceService;
import com.moldy.moldymarket.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderFundsService {
    private final OrderRepository orderRepository;
    private final OrderFundsRepository fundsRepository;
    private final EscrowHoldRepository escrowHoldRepository;
    private final StoreRepository storeRepository;
    private final WalletService walletService;
    private final UserRepository userRepository;
    private final TransferEvidenceService transferEvidenceService;
    private final ApplicationEventPublisher eventPublisher;
    private final FileStorageService fileStorageService;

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

        OrderFunds funds = fundsRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (funds == null || !funds.isHeld()) return;

        if (funds.getSellerPayoutAmount().signum() == 0) {
            funds.capture(Instant.now());
            fundsRepository.save(funds);
            return;
        }

        User seller = userRepository.findById(verifiedRecipient(order, funds))
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        Instant now = Instant.now();
        if (hasBankAccount(seller)) {
            funds.requestBankTransfer(
                    seller.getBankName(),
                    seller.getBankAccountNumber(),
                    seller.getFullName(),
                    now
            );
            fundsRepository.save(funds);

            log.info(
                    "Seller bank settlement queued. orderId={}, sellerId={}",
                    orderId,
                    seller.getId()
            );
            return;
        }
        funds.capture(now);
        boolean credited = walletService.creditSellerPayout(
                seller.getId(), orderId, order.getOrderCode(), funds.getSellerPayoutAmount());
        if (!credited && funds.getReconciledOwnerId() != null) {
            throw new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        }

        fundsRepository.save(funds);
        log.info(
                "Seller payout credited to wallet. orderId={}, sellerId={}",
                orderId,
                seller.getId()
        );
    }

    @Transactional
    public void claimSettlement(UUID orderId, UUID adminId) {
        lockOrder(orderId);
        var funds = fundsRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED));
        funds.claimTransfer(adminId);
    }

    @Transactional
    public void settleInvalidAccount(UUID orderId, UUID adminId, String reason, boolean confirmedNotTransferred) {
        // Serialize with bank completion and retain the original bank snapshot for reconciliation.
        var order = lockOrder(orderId);
        var funds = fundsRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED));
        if (order.getStoreId() == null || order.getStatus() != OrderStatus.COMPLETED) {
            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }
        if (!funds.isPendingBankTransfer()) throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        TransferClaim.requireOwner(funds.getTransferClaim(), adminId);
        var ownerId = storeRepository.findByIdForUpdate(order.getStoreId())
                .map(Store::getOwnerId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED));
        requireReconciledOwner(funds, ownerId);
        funds.settleInvalidBankAccount(adminId, ownerId, reason, confirmedNotTransferred, Instant.now());
        if (!walletService.creditSellerPayout(ownerId, orderId, order.getOrderCode(), funds.getSellerPayoutAmount())) {
            // A pending transfer with an existing wallet entry must be reconciled before closing it.
            throw new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        }
        eventPublisher.publishEvent(new SellerSettlementCompletedEvent(orderId, ownerId, order.getOrderCode(),
                funds.getSellerPayoutAmount(), funds.getInvalidBankReason()));
    }

    @Transactional
    public void completeBankTransfer(
            UUID orderId,
            List<UUID> evidenceFileIds,
            String note,
            UUID adminId
    ) {
        if (orderId == null || adminId == null
                || evidenceFileIds == null
                || evidenceFileIds.isEmpty()
                || evidenceFileIds.size() > 5) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        // 1. Lock order to prevent concurrent settlement operations.
        Order order = lockOrder(orderId);

        // 2. Lock funds to prevent completing the same settlement twice.
        OrderFunds funds = fundsRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED)
                );

        // 3. Only pending bank transfers can be completed.
        if (!funds.isPendingBankTransfer()) {
            throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        }
        TransferClaim.requireOwner(funds.getTransferClaim(), adminId);
        UUID recipientId = verifiedRecipient(order, funds);

        // 4. Validate and link every evidence file.
        fileStorageService.validateAndLinkFiles(
                evidenceFileIds,
                adminId,
                FilePurpose.TRANSFER_EVIDENCE
        );

        Instant now = Instant.now();

        // 5. Change the settlement state.
        // Keep the first file ID as a temporary fallback.
        funds.completeBankTransfer(evidenceFileIds.get(0), now);
        fundsRepository.save(funds);

        // 6. Record the complete evidence collection.
        transferEvidenceService.record(
                EvidenceKind.SELLER_SETTLEMENT,
                TransferEvidenceService.REF_SELLER_PAYOUT,
                orderId.toString(),
                evidenceFileIds,
                note,
                adminId
        );

        // 7. Notify the seller through the existing notification pipeline.
        eventPublisher.publishEvent(
                new SellerSettlementCompletedEvent(
                        order.getId(),
                        recipientId,
                        order.getOrderCode(),
                        funds.getSellerPayoutAmount()
                )
        );

        // Deliberately do not credit the seller wallet here.
        log.info(
                "Seller bank settlement completed. orderId={}, sellerId={}, adminId={}, evidenceCount={}",
                orderId,
                recipientId,
                adminId,
                evidenceFileIds.size()
        );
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
        refundToBuyerByAdmin(order);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refundPendingOrderOfLockedSeller(UUID orderId, Payment payment) {
        Order order = lockOrder(orderId);
        if (order.getStatus() != OrderStatus.PENDING_CONFIRMED) {
            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }
        validateOnlinePayment(order, payment);
        // A staff member who created the listing may not own the store.
        UUID ownerId = order.getStoreId() == null ? order.getSellerId()
                : storeRepository.findById(order.getStoreId()).map(Store::getOwnerId)
                        .orElseThrow(() -> new AppException(ErrorCode.INVALID_ORDER_STATE));
        userRepository.findByIdForUpdate(ownerId)
                .filter(owner -> owner.getStatus() == UserStatus.LOCKED && owner.getLockedUntil() == null)
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_ORDER_STATE));
        refundToBuyerByAdmin(order);
    }

    private void refundToBuyerByAdmin(Order order) {
        UUID orderId = order.getId();
        OrderFunds funds = fundsRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED));
        if (order.getTotalAmount() == null || funds.getBuyerPaidAmount() == null
                || funds.getBuyerPaidAmount().compareTo(order.getTotalAmount()) != 0) {
            throw new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        }
        Instant now = Instant.now();
        funds.refund(now);
        walletService.creditOrderAdminRefund(
                order.getBuyerId(), orderId, order.getOrderCode(), funds.getBuyerPaidAmount());
        order.setStatus(OrderStatus.REFUNDED);
        order.setCancelledBy(CancelledBy.ADMIN);
        order.setCancelledAt(now);
        order.setUpdatedAt(now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refundSellerCancelledOrder(
            UUID orderId,
            Payment payment
    ) {
        // 1. Validate input.
        if (orderId == null || payment == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        // 2. Lock the order.
        Order order = lockOrder(orderId);

        // 3. Validate cancellation and payment information.
        validateSellerCancellationRefund(order, payment);
        refundHeldOrder(order);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refundUnconfirmedOrder(UUID orderId, Payment payment) {
        var order = lockOrder(orderId);
        if (order.getStatus() != OrderStatus.PENDING_CONFIRMED) throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        validateOnlinePayment(order, payment);
        refundHeldOrder(order);
    }

    private void refundHeldOrder(Order order) {
        UUID orderId = order.getId();
        // 4. Lock the financial record for this individual order.
        OrderFunds funds = fundsRepository
                .findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new AppException(
                        ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
                ));

        // 5. Validate the financial amount.
        BigDecimal refundAmount = funds.getBuyerPaidAmount();

        if (refundAmount == null
                || refundAmount.signum() < 0
                || order.getTotalAmount() == null
                || refundAmount.compareTo(order.getTotalAmount()) != 0) {

            throw new AppException(
                    ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
            );
        }

        // 6. A repeated refund must not credit the wallet again.
        if (funds.getState() == State.REFUNDED) {
            return;
        }

        // 7. Only held funds are eligible for cancellation refunds.
        if (!funds.isHeld()) {
            throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        }

        // 8. Mark the order funds as refunded.
        Instant now = Instant.now();

        funds.refund(now);

        // 9. Credit the buyer's wallet when money was collected.
        if (refundAmount.signum() > 0) {
            walletService.creditSellerCancellationRefund(
                    order.getBuyerId(),
                    order.getId(),
                    order.getOrderCode(),
                    refundAmount
            );
        }

        log.info(
                "Seller cancellation refund processed. orderId={}, buyerId={}, amount={}",
                order.getId(),
                order.getBuyerId(),
                refundAmount
        );
    }

    @Transactional(readOnly = true)
    public PagedResponse<AdminSettlementResponse> getPendingBankSettlements(
            Pageable pageable
    ){
        var page = fundsRepository.findPendingSettlements(
                State.PENDING_BANK_TRANSFER,
                pageable
        );

        return PagedResponse.of(
                page,
                page.getContent().stream()
                        .map(row -> AdminSettlementResponse.from(row.getFunds(), row.getOrderCode(),
                                row.getRecipientId(), row.getReturnDeadline()))
                        .toList(),
                pageable
        );
    }

    @Transactional(readOnly = true)
    public AdminSettlementDetailResponse getSettlement(UUID orderId, UUID viewerId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));

        OrderFunds funds = fundsRepository.findById(orderId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED)
                );

        AdminSettlementResponse settlement = AdminSettlementResponse.from(
                funds,
                order.getOrderCode(),
                funds.getFallbackWalletOwnerId() != null ? funds.getFallbackWalletOwnerId() : payoutRecipientId(order),
                order.getReturnDeadline(), viewerId
        );

        TransferEvidenceResponse evidence = transferEvidenceService
                .findForAdmin(
                        TransferEvidenceService.REF_SELLER_PAYOUT,
                        orderId.toString()
                )
                .orElse(null);

        return new AdminSettlementDetailResponse(settlement, evidence, order.getStoreId() != null,
                funds.getInvalidBankReason());
    }

    private void validateSellerCancellationRefund(
            Order order,
            Payment payment
    ) {
        // 1. Only seller-cancelled orders are eligible.
        if (order.getStatus() != OrderStatus.CANCELLED
                || order.getCancelledBy() != CancelledBy.SELLER
                || order.getCancelledAt() == null
                || order.getCancelReasonCode() == null) {

            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }

        validateOnlinePayment(order, payment);
    }

    private void validateOnlinePayment(Order order, Payment payment) {
        // Only successfully paid online orders qualify.
        if (payment.getMethod() != PaymentMethod.ONLINE_BANKING
                || payment.getStatus() != PaymentStatus.SUCCESSFUL
                || payment.getPaidAt() == null
                || order.getPaidAt() == null) {

            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }

        // 3. Validate checkout group.
        if (order.getCheckoutGroup() == null
                || order.getCheckoutGroup().getId() == null
                || order.getCheckoutGroup().getStatus()
                != CheckoutGroupStatus.PAID) {

            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }

        // 4. Ensure the payment belongs to this checkout.
        if (!Objects.equals(
                payment.getCheckoutGroupId(),
                order.getCheckoutGroup().getId()
        )) {
            throw new AppException(
                    ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
            );
        }

        // 5. Ensure the payment belongs to the buyer.
        if (order.getBuyerId() == null
                || !Objects.equals(
                payment.getPayerId(),
                order.getBuyerId()
        )) {

            throw new AppException(
                    ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
            );
        }
    }
    private UUID verifiedRecipient(Order order, OrderFunds funds) {
        if (funds.getReconciledOwnerId() == null) return payoutRecipientId(order);
        if (order.getStoreId() == null) throw new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        UUID ownerId = storeRepository.findByIdForUpdate(order.getStoreId())
                .map(Store::getOwnerId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED));
        requireReconciledOwner(funds, ownerId);
        return ownerId;
    }

    private void requireReconciledOwner(OrderFunds funds, UUID ownerId) {
        if (funds.getReconciledOwnerId() != null && !funds.getReconciledOwnerId().equals(ownerId)) {
            throw new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        }
    }

    private UUID payoutRecipientId(Order order) {
        if (order.getStoreId() == null) return order.getSellerId();
        return storeRepository.findById(order.getStoreId())
                .map(Store::getOwnerId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED));
    }

    private boolean hasBankAccount(User seller){
        return seller.getBankName() != null
                && !seller.getBankName().isBlank()
                && seller.getBankAccountNumber() != null
                && !seller.getBankAccountNumber().isBlank();
    }

    private Order lockOrder(UUID orderId) {
        return orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));
    }
}
