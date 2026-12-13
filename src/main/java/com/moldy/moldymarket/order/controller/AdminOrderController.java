package com.moldy.moldymarket.order.controller;

import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.order.dto.response.AdminOrderDetailResponse;
import com.moldy.moldymarket.order.dto.response.AdminOrderSummaryResponse;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.service.OrderService;
import com.moldy.moldymarket.security.PermissionConstants;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/orders")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN') and hasAuthority('"
        + PermissionConstants.ADMIN_PORTAL_ACCESS + "')")
public class AdminOrderController {
    private final OrderService orderService;

    @GetMapping
    public ApiResponse<PagedResponse<AdminOrderSummaryResponse>> getAdminOrders(
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            Pageable pageable) {
        return ApiResponse.success(orderService.getAdminOrders(status, keyword, from, to, pageable));
    }

    @GetMapping("/{orderId}")
    public ApiResponse<AdminOrderDetailResponse> getAdminOrderDetail(@PathVariable UUID orderId) {
        return ApiResponse.success(orderService.getAdminOrderDetail(orderId));
    }
}
