package com.moldy.moldymarket.payment.service;

import com.moldy.moldymarket.adminaudit.AdminAuditEntry.Action;
import com.moldy.moldymarket.adminaudit.AdminAuditService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.payment.dto.request.RefundPaymentTransactionRequest;
import com.moldy.moldymarket.payment.dto.response.AdminPaymentTransactionResponse;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.entity.PaymentTransaction;
import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.enums.TransferType;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.payment.repository.PaymentTransactionRepository;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AdminPaymentTransactionService {

    private static final Set<MatchStatus> REFUNDABLE_STATUSES = Set.of(
            MatchStatus.LATE,
            MatchStatus.DUPLICATE,
            MatchStatus.AMOUNT_MISMATCH,
            MatchStatus.UNMATCHED
    );

    private final PaymentTransactionRepository paymentTransactionRepository;
    private final PaymentRepository paymentRepository;
    private final UserRepository userRepository;
    private final WalletService walletService;
    private final AdminAuditService adminAuditService;

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public PagedResponse<AdminPaymentTransactionResponse> listTransactions(
            MatchStatus matchStatus, boolean pendingReconciliationOnly, Pageable pageable) {
        Page<PaymentTransaction> page;
        if (matchStatus != null) {
            page = paymentTransactionRepository.findByMatchStatus(matchStatus, pageable);
        } else if (pendingReconciliationOnly) {
            page = paymentTransactionRepository.findByMatchStatusIn(REFUNDABLE_STATUSES, pageable);
        } else {
            page = paymentTransactionRepository.findAll(pageable);
        }

        List<String> codes = page.getContent().stream()
                .map(PaymentTransaction::getPaymentCode)
                .filter(code -> code != null && !code.isBlank())
                .distinct()
                .toList();
        Map<String, Payment> paymentsByCode = codes.isEmpty()
                ? Map.of()
                : paymentRepository.findAllByPaymentCodeIn(codes).stream()
                        .filter(payment -> payment.getPaymentCode() != null)
                        .collect(Collectors.toMap(
                                Payment::getPaymentCode,
                                Function.identity(),
                                (existing, ignored) -> existing
                        ));

        List<AdminPaymentTransactionResponse> content = page.getContent().stream()
                .map(tx -> toResponse(tx, tx.getPaymentCode() == null ? null : paymentsByCode.get(tx.getPaymentCode())))
                .toList();
        return PagedResponse.of(page, content, pageable);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public AdminPaymentTransactionResponse refundToBuyerWallet(
            UUID transactionId, RefundPaymentTransactionRequest request) {
        PaymentTransaction tx = paymentTransactionRepository.findByIdForUpdate(transactionId)
                .orElseThrow(() -> new AppException(ErrorCode.PAYMENT_NOT_EXISTED));

        if (tx.getTransferType() != TransferType.IN
                || tx.getTransferAmount() == null
                || tx.getTransferAmount().compareTo(BigDecimal.ZERO) <= 0
                || !REFUNDABLE_STATUSES.contains(tx.getMatchStatus())) {
            throw new AppException(ErrorCode.INVALID_PAYMENT_STATE);
        }

        Payment linkedPayment = tx.getPaymentCode() == null || tx.getPaymentCode().isBlank()
                ? null
                : paymentRepository.findByPaymentCode(tx.getPaymentCode()).orElse(null);

        UUID requestedBuyerId = request == null ? null : request.buyerId();
        UUID targetBuyerId;
        if (linkedPayment != null && linkedPayment.getPayerId() != null) {
            if (requestedBuyerId != null && !Objects.equals(requestedBuyerId, linkedPayment.getPayerId())) {
                throw new AppException(ErrorCode.INVALID_REQUEST, "buyerId does not match payment payer");
            }
            targetBuyerId = linkedPayment.getPayerId();
        } else {
            if (requestedBuyerId == null) {
                throw new AppException(ErrorCode.INVALID_REQUEST, "buyerId is required for unmatched payment transactions");
            }
            if (!userRepository.existsById(requestedBuyerId)) {
                throw new AppException(ErrorCode.USER_NOT_FOUND);
            }
            targetBuyerId = requestedBuyerId;
        }

        MatchStatus previousStatus = tx.getMatchStatus();
        walletService.creditPaymentTransactionRefund(
                targetBuyerId, tx.getId(), tx.getPaymentCode(), tx.getTransferAmount());
        tx.recordMatch(tx.getPaymentCode(), MatchStatus.REFUNDED);
        if (request != null && request.note() != null && !request.note().isBlank()) {
            tx.setDescription(request.note().trim());
        }
        adminAuditService.record(Action.PAYMENT_TX_REFUND, tx.getId(), previousStatus, MatchStatus.REFUNDED);

        return toResponse(tx, linkedPayment, targetBuyerId);
    }

    private AdminPaymentTransactionResponse toResponse(PaymentTransaction tx, Payment payment) {
        return toResponse(tx, payment, payment == null ? null : payment.getPayerId());
    }

    private AdminPaymentTransactionResponse toResponse(
            PaymentTransaction tx, Payment payment, UUID payerId) {
        return new AdminPaymentTransactionResponse(
                tx.getId(),
                tx.getProvider(),
                tx.getExternalId(),
                tx.getGateway(),
                tx.getAccountNumber(),
                tx.getPaymentCode(),
                tx.getContent(),
                tx.getTransferType(),
                tx.getTransferAmount(),
                tx.getReferenceCode(),
                tx.getMatchStatus(),
                tx.getTransactionDate(),
                tx.getReceivedAt(),
                payment == null ? null : payment.getCheckoutGroupId(),
                payerId
        );
    }
}
