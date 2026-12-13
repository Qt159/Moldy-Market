package com.moldy.moldymarket.appraisal.request.controller;

import com.moldy.moldymarket.appraisal.request.dto.request.CreateAppraisalRequestDto;
import com.moldy.moldymarket.appraisal.request.dto.response.AppraisalRequestResponse;
import com.moldy.moldymarket.appraisal.request.service.AppraisalRequestService;
import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.security.user.CustomUserDetails;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import static com.moldy.moldymarket.config.PaginationConfig.validateSort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/appraisal-requests")
@RequiredArgsConstructor
public class AppraisalRequestController {

    private final AppraisalRequestService requestService;

    @PreAuthorize("hasAuthority('" + PermissionConstants.APPRAISAL_REQUEST_CREATE + "')")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AppraisalRequestResponse> create(
            @Valid @RequestBody CreateAppraisalRequestDto dto,
            @AuthenticationPrincipal CustomUserDetails userDetails) {
        return ApiResponse.success(
                requestService.create(dto, userDetails.getUserId()));
    }

    @PreAuthorize("hasAnyAuthority('" + PermissionConstants.APPRAISAL_REQUEST_CREATE + "', '" + PermissionConstants.APPRAISAL_QUEUE_VIEW + "')")
    @GetMapping("/{requestId}")
    public ApiResponse<AppraisalRequestResponse> getById(
            @PathVariable UUID requestId, @AuthenticationPrincipal CustomUserDetails userDetails) {
        return ApiResponse.success(requestService.getById(requestId, userDetails.getUserId()));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.APPRAISAL_REQUEST_CREATE + "')")
    @GetMapping("/my-requests")
    public ApiResponse<Page<AppraisalRequestResponse>> getMyRequests(
            @AuthenticationPrincipal CustomUserDetails userDetails,
            @PageableDefault(size = 20, sort = "createdAt") Pageable pageable) {
        return ApiResponse.success(
                requestService.getMyRequests(userDetails.getUserId(), validateSort(pageable, "id", "createdAt")));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.APPRAISAL_QUEUE_VIEW + "')")
    @GetMapping("/market/open")
    public ApiResponse<Page<AppraisalRequestResponse>> getOpenRequests(
            @AuthenticationPrincipal CustomUserDetails userDetails,
            @PageableDefault(size = 20, sort = "createdAt") Pageable pageable) {
        return ApiResponse.success(requestService.getOpenRequests(userDetails.getUserId(), validateSort(pageable, "id", "createdAt")));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.APPRAISAL_REQUEST_CREATE + "')")
    @PatchMapping("/{requestId}/cancel")
    public ApiResponse<Void> cancel(
            @PathVariable UUID requestId,
            @AuthenticationPrincipal CustomUserDetails userDetails) {
        requestService.cancel(requestId, userDetails.getUserId());

        return ApiResponse.success(null);
    }
}
