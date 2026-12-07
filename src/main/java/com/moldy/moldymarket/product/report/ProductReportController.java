package com.moldy.moldymarket.product.report;

import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.common.response.PagedResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class ProductReportController {
    private final ProductReportService reports;

    @PreAuthorize("isAuthenticated()")
    @PostMapping("/api/v1/product-reports/{productId}")
    public ApiResponse<ProductReportService.Item> submit(
            @PathVariable UUID productId, @Valid @RequestBody ProductReportService.Submission request) {
        return ApiResponse.success(reports.submit(productId, request));
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/api/v1/product-reports/me")
    public ApiResponse<PagedResponse<ProductReportService.Item>> mine(Pageable pageable) {
        return ApiResponse.success(reports.mine(pageable));
    }

    @PreAuthorize("hasRole('ADMIN') and hasAuthority('PRODUCT_MODERATE')")
    @GetMapping("/api/v1/admin/product-reports")
    public ApiResponse<PagedResponse<ProductReportService.Item>> queue(
            @RequestParam(required = false) ProductReport.Status status, Pageable pageable) {
        return ApiResponse.success(reports.queue(status, pageable));
    }

    @PreAuthorize("hasRole('ADMIN') and hasAuthority('PRODUCT_MODERATE')")
    @PatchMapping("/api/v1/admin/product-reports/{id}")
    public ApiResponse<ProductReportService.Item> resolve(
            Authentication authentication, @PathVariable UUID id, @Valid @RequestBody ProductReportService.Decision decision) {
        return ApiResponse.success(reports.resolve(authentication, id, decision));
    }
}
