package com.moldy.moldymarket.appraisal.request.dto.response;

import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequestStatus;
import com.moldy.moldymarket.common.storage.dto.response.MediaViewResponse;
import com.moldy.moldymarket.product.entity.ProductCondition;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record AppraisalRequestResponse(
    UUID id,
    UUID listingId,
    UUID sellerId,
    String description,
    BigDecimal expectedPrice,
    AppraisalRequestStatus status,
    Instant deadline,
    Instant createdAt,
    Instant updatedAt,
    ListingPreview listing
) {
    public record ListingPreview(
            String title, String description, ProductCondition condition,
            List<String> images, List<MediaViewResponse> media, boolean pendingAppraisal
    ) {}
}
