package com.moldy.moldymarket.order.controller;

import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.order.dto.response.AdminSettlementDetailResponse;
import com.moldy.moldymarket.order.dto.request.CompleteBankTransferRequest;
import com.moldy.moldymarket.order.dto.request.InvalidSettlementAccountRequest;
import com.moldy.moldymarket.order.dto.response.AdminOrderDetailResponse;
import com.moldy.moldymarket.order.dto.response.AdminOrderSummaryResponse;
import com.moldy.moldymarket.order.dto.response.AdminSettlementResponse;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.service.OrderFundsService;
import com.moldy.moldymarket.order.service.OrderService;
import com.moldy.moldymarket.security.PermissionConstants;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/orders")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN') and hasAuthority('"
        + PermissionConstants.ADMIN_PORTAL_ACCESS + "')")
public class AdminOrderController {
    private final OrderService orderService;
    private final OrderFundsService orderFundsService;
    private final CurrentUser currentUser;

    @GetMapping
    public ApiResponse<PagedResponse<AdminOrderSummaryResponse>> getAdminOrders(
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            Pageable pageable) {
        return ApiResponse.success(orderService.getAdminOrders(status, keyword, from, to, pageable));
    }

    //admin queue: only settlements that need manual bank transfer
    @GetMapping("/settlements/pending")
    public ApiResponse<PagedResponse<AdminSettlementResponse>> getPendingSettlements(
            Pageable pageable
    ) {
        return ApiResponse.success(
                orderFundsService.getPendingBankSettlements(pageable)
        );
    }

    //settlement detail for a particular order
    @GetMapping("/{orderId}")
    public ApiResponse<AdminOrderDetailResponse> getAdminOrderDetail(@PathVariable UUID orderId) {
        return ApiResponse.success(orderService.getAdminOrderDetail(orderId));
    }

    @PostMapping("/{orderId}/settlement/claim")
    public ApiResponse<Void> claimSettlement(@PathVariable UUID orderId) {
        orderFundsService.claimSettlement(orderId, currentUser.findCurrentUser().getId());
        return ApiResponse.success(null);
    }

    @PostMapping("/{orderId}/settlement/invalid-account")
    public ApiResponse<Void> settleInvalidAccount(
            @PathVariable UUID orderId, @Valid @RequestBody InvalidSettlementAccountRequest request) {
        orderFundsService.settleInvalidAccount(orderId, currentUser.findCurrentUser().getId(),
                request.reason(), request.confirmedNotTransferred());
        return ApiResponse.success(null);
    }

    //call after the admin has actually transferred the money
    @PostMapping("/{orderId}/settlement/complete")
    public ApiResponse<Void> completeBankTransfer(
            @PathVariable UUID orderId,
            @Valid @RequestBody CompleteBankTransferRequest request
    ) {
        UUID adminId = currentUser.findCurrentUser().getId();

        orderFundsService.completeBankTransfer(
                orderId,
                request.fileIds(),
                request.note(),
                adminId
        );

        return ApiResponse.success(null);
    }

    @GetMapping("/{orderId}/settlement")
    public ResponseEntity<ApiResponse<AdminSettlementDetailResponse>> getSettlement(
            @PathVariable UUID orderId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(orderFundsService.getSettlement(orderId, currentUser.findCurrentUser().getId())));
    }
}
