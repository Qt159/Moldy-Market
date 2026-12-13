package com.moldy.moldymarket.appraisal.assignment.dto.response;

import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalAssignmentStatus;
import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalSourceType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record AppraisalAssignmentResponse(

    UUID id,
    UUID appraisalRequestId,
    UUID sellerId,
    UUID appraiserId,
    UUID applicationId,
    UUID invitationId,
    AppraisalSourceType sourceType,
    BigDecimal agreedFee,
    UUID conversationId,
    AppraisalAssignmentStatus status,
    Instant assignedAt,
    Instant startedAt,
    Instant completedAt,
    Instant createdAt,
    Instant updatedAt,
    UUID appraiserProfileId,
    String appraiserName,
    String appraiserAvatarUrl,
    BigDecimal appraiserRating,
    Integer appraiserReviewCount,
    Integer appraiserCompletedCount,
    List<String> appraiserSpecialties,
    String listingTitle,
    String listingThumbnailUrl,
    BigDecimal expectedPrice,
    Instant requestDeadline,
    String latestReportStatus,
    BigDecimal latestAssessedValue,
    Integer rejectionCount
) {
    public AppraisalAssignmentResponse(
            UUID id,
            UUID appraisalRequestId,
            UUID sellerId,
            UUID appraiserId,
            UUID applicationId,
            UUID invitationId,
            AppraisalSourceType sourceType,
            BigDecimal agreedFee,
            UUID conversationId,
            AppraisalAssignmentStatus status,
            Instant assignedAt,
            Instant startedAt,
            Instant completedAt,
            Instant createdAt,
            Instant updatedAt
    ) {
        this(id, appraisalRequestId, sellerId, appraiserId, applicationId, invitationId, sourceType,
                agreedFee, conversationId, status, assignedAt, startedAt, completedAt, createdAt, updatedAt,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }
}