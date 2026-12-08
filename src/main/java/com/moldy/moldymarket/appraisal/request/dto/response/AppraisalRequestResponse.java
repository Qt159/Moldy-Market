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
    ListingPreview listing,
    UUID assignmentId,
    String assignmentStatus,
    String latestReportStatus,
    BigDecimal latestAssessedValue,
    String appraiserName
) {
    public AppraisalRequestResponse(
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
        this(id, listingId, sellerId, description, expectedPrice, status, deadline, createdAt, updatedAt,
                listing, null, null, null, null, null);
    }

    public record ListingPreview(
            String title, String description, ProductCondition condition,
            List<String> images, List<MediaViewResponse> media, boolean pendingAppraisal,
            UUID categoryId, String categoryName, BigDecimal referencePrice
    ) {
        public ListingPreview(String title, String description, ProductCondition condition,
                List<String> images, List<MediaViewResponse> media, boolean pendingAppraisal) {
            this(title, description, condition, images, media, pendingAppraisal, null, null, null);
        }
    }
}
