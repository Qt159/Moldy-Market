package com.moldy.moldymarket.payment.controller;

import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.payment.dto.request.RefundPaymentTransactionRequest;
import com.moldy.moldymarket.payment.dto.response.AdminPaymentTransactionResponse;
import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.service.AdminPaymentTransactionService;
import com.moldy.moldymarket.security.PermissionConstants;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

import static com.moldy.moldymarket.config.PaginationConfig.validateSort;

@RestController
@RequestMapping("/api/v1/admin/payment-transactions")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('" + PermissionConstants.ADMIN_PORTAL_ACCESS + "')")
public class AdminPaymentTransactionController {

    private final AdminPaymentTransactionService adminPaymentTransactionService;

    @GetMapping
    public ResponseEntity<ApiResponse<PagedResponse<AdminPaymentTransactionResponse>>> list(
            @RequestParam(required = false) MatchStatus matchStatus,
            @RequestParam(defaultValue = "false") boolean pendingReconciliationOnly,
            @PageableDefault(size = 20, sort = "receivedAt", direction = Sort.Direction.DESC) Pageable pageable) {
        Pageable safePageable = validateSort(pageable, "receivedAt", "transactionDate", "transferAmount", "id");
        return ResponseEntity.ok(ApiResponse.success(
                adminPaymentTransactionService.listTransactions(matchStatus, pendingReconciliationOnly, safePageable)));
    }

    @PostMapping("/{transactionId}/refund")
    public ResponseEntity<ApiResponse<AdminPaymentTransactionResponse>> refundToBuyerWallet(
            @PathVariable UUID transactionId,
            @Valid @RequestBody(required = false) RefundPaymentTransactionRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                adminPaymentTransactionService.refundToBuyerWallet(transactionId, request)));
    }
}
