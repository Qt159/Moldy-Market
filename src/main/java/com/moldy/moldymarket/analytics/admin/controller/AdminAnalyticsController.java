package com.moldy.moldymarket.analytics.admin.controller;

import com.moldy.moldymarket.analytics.admin.dto.AdminAnalyticsOverviewResponse;
import com.moldy.moldymarket.analytics.admin.service.AdminAnalyticsService;
import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.security.PermissionConstants;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@Tag(name = "Thống kê quản trị (Admin Analytics)",
        description = "Tổng quan kinh doanh, dòng tiền ký quỹ và xu hướng theo ngày toàn sàn")
@RestController
@RequestMapping("/api/v1/admin/analytics")
@PreAuthorize("hasRole('ADMIN') and hasAuthority('" + PermissionConstants.ANALYTICS_SYSTEM_VIEW + "')")
@RequiredArgsConstructor
public class AdminAnalyticsController {

    private final AdminAnalyticsService adminAnalyticsService;

    @Operation(summary = "Tổng quan thống kê & tài chính toàn sàn",
            description = "Trả GMV, doanh thu hoàn tất, phí nền tảng, dòng tiền ký quỹ, biểu đồ ngày và top danh mục/gian hàng")
    @GetMapping("/overview")
    public ApiResponse<AdminAnalyticsOverviewResponse> getOverview(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate to
    ) {
        return ApiResponse.success(adminAnalyticsService.getOverview(from, to));
    }
}
