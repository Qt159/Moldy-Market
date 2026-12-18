package com.moldy.moldymarket.order.service;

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
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.event.SellerSettlementCompletedEvent;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.user.entity.User;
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

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderFundsService {
    private final OrderRepository orderRepository;
    private final OrderFundsRepository fundsRepository;
    private final EscrowHoldRepository escrowHoldRepository;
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

        User seller = userRepository.findById(order.getSellerId())
                        .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        //if users have already linked their bank account
        Instant now = Instant.now();
        boolean hasBankAccount = hasBankAccount(seller);
        if(hasBankAccount){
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
        walletService.creditSellerPayout(
                order.getSellerId(), orderId, order.getOrderCode(), funds.getSellerPayoutAmount());

        fundsRepository.save(funds);
        log.info(
                "Seller payout credited to wallet. orderId={}, sellerId={}",
                orderId,
                seller.getId()
        );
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
                        order.getSellerId(),
                        order.getOrderCode(),
                        funds.getSellerPayoutAmount()
                )
        );

        // Deliberately do not credit the seller wallet here.
        log.info(
                "Seller bank settlement completed. orderId={}, sellerId={}, adminId={}, evidenceCount={}",
                orderId,
                order.getSellerId(),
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

    @Transactional(readOnly = true)
    public PagedResponse<AdminSettlementResponse> getPendingBankSettlements(
            Pageable pageable
    ){
        var page = fundsRepository.findAllByStateOrderBySettlementRequestedAtAsc(
                State.PENDING_BANK_TRANSFER,
                pageable
        );

        return PagedResponse.of(
                page,
                page.getContent().stream()
                        .map(funds -> {
                            Order order = orderRepository.findById(funds.getOrderId())
                                    .orElseThrow(() ->
                                            new AppException(ErrorCode.ORDER_NOT_EXISTED)
                                    );

                            return AdminSettlementResponse.from(
                                    funds,
                                    order.getOrderCode(),
                                    order.getSellerId(),
                                    order.getReturnDeadline()
                            );
                        })
                        .toList(),
                pageable
        );
    }

    @Transactional(readOnly = true)
    public AdminSettlementDetailResponse getSettlement(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));

        OrderFunds funds = fundsRepository.findById(orderId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED)
                );

        AdminSettlementResponse settlement = AdminSettlementResponse.from(
                funds,
                order.getOrderCode(),
                order.getSellerId(),
                order.getReturnDeadline()
        );

        TransferEvidenceResponse evidence = transferEvidenceService
                .findForAdmin(
                        TransferEvidenceService.REF_SELLER_PAYOUT,
                        orderId.toString()
                )
                .orElse(null);

        return new AdminSettlementDetailResponse(settlement, evidence);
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
