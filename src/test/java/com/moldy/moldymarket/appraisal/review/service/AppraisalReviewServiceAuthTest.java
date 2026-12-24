package com.moldy.moldymarket.appraisal.review.service;

import com.moldy.moldymarket.appraisal.assignment.entity.AppraisalAssignment;
import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalAssignmentStatus;
import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.appraisal.report.enums.AppraisalReportStatus;
import com.moldy.moldymarket.appraisal.report.repository.AppraisalReportRepository;
import com.moldy.moldymarket.appraisal.review.dto.request.CreateAppraisalReviewDto;
import com.moldy.moldymarket.appraisal.review.dto.response.AppraisalReviewResponse;
import com.moldy.moldymarket.appraisal.review.entity.AppraisalReview;
import com.moldy.moldymarket.appraisal.review.mapper.AppraisalReviewMapper;
import com.moldy.moldymarket.appraisal.review.repository.AppraisalReviewRepository;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AppraisalReviewServiceAuthTest {

    @Mock AppraisalReviewRepository reviewRepository;
    @Mock AppraisalAssignmentRepository assignmentRepository;
    @Mock AppraisalReportRepository reportRepository;
    @Mock AppraisalReviewMapper reviewMapper;
    @Mock ApplicationEventPublisher events;

    @InjectMocks
    AppraisalReviewService reviewService;

    private UUID assignmentId;
    private UUID appraiserId;
    private UUID sellerId;

    private AppraisalAssignment completedAssignment;
    private CreateAppraisalReviewDto validDto;

    @BeforeEach
    void setUp() {
        assignmentId = UUID.randomUUID();
        appraiserId  = UUID.randomUUID();
        sellerId     = UUID.randomUUID();

        completedAssignment = mock(AppraisalAssignment.class);
        when(completedAssignment.getSellerId()).thenReturn(sellerId);
        lenient().when(completedAssignment.getId()).thenReturn(assignmentId);
        lenient().when(completedAssignment.getAppraiserId()).thenReturn(appraiserId);
        lenient().when(completedAssignment.getStatus()).thenReturn(AppraisalAssignmentStatus.COMPLETED);

        validDto = new CreateAppraisalReviewDto(5, 4, 5, 5, 4, "Excellent", true);

    }

    // -------------------------------------------------------------------------
    // Test 1: direct seller can create a review
    // -------------------------------------------------------------------------
    @Test
    void create_allowsSellerDirect() {
        stubSuccessPath();

        AppraisalReview savedReview = buildReview();
        AppraisalReviewResponse response = buildResponse(savedReview);
        when(reviewRepository.save(any(AppraisalReview.class))).thenReturn(savedReview);
        when(reviewMapper.toEntity(any(), eq(assignmentId), eq(sellerId), eq(appraiserId)))
                .thenReturn(savedReview);
        when(reviewMapper.toResponse(savedReview)).thenReturn(response);

        AppraisalReviewResponse result = reviewService.create(assignmentId, sellerId, validDto);

        assertThat(result).isNotNull();
        assertThat(result.assignmentId()).isEqualTo(assignmentId);
    }

    // -------------------------------------------------------------------------
    // Reviews are scoped to the seller on the assignment, not all store members.
    @Test
    void create_rejectsStaffWhoAreNotTheAssignmentSeller() {
        UUID staffId = UUID.randomUUID();
        when(assignmentRepository.findByIdForUpdate(assignmentId))
                .thenReturn(Optional.of(completedAssignment));

        assertThatThrownBy(() -> reviewService.create(assignmentId, staffId, validDto))
                .isInstanceOfSatisfying(AppException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        verifyNoInteractions(reviewRepository, events);
    }
    // Test 3: unauthorized user is rejected with FORBIDDEN
    // -------------------------------------------------------------------------
    @Test
    void create_rejectsUnauthorizedUser() {
        UUID unauthorizedUser = UUID.randomUUID();

        when(assignmentRepository.findByIdForUpdate(assignmentId))
                .thenReturn(Optional.of(completedAssignment));

        assertThatThrownBy(() -> reviewService.create(assignmentId, unauthorizedUser, validDto))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.FORBIDDEN));
    }

    // -------------------------------------------------------------------------
    // Test 4: assignment not completed → DATA_CONFLICT
    // -------------------------------------------------------------------------
    @Test
    void create_rejectsWhenAssignmentNotCompleted() {
        // Override the status stub to return IN_PROGRESS for this test
        when(completedAssignment.getStatus()).thenReturn(AppraisalAssignmentStatus.IN_PROGRESS);

        when(assignmentRepository.findByIdForUpdate(assignmentId))
                .thenReturn(Optional.of(completedAssignment));

        assertThatThrownBy(() -> reviewService.create(assignmentId, sellerId, validDto))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.DATA_CONFLICT));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private void stubSuccessPath() {
        when(assignmentRepository.findByIdForUpdate(assignmentId))
                .thenReturn(Optional.of(completedAssignment));
        when(reportRepository.existsByAssignmentIdAndStatus(assignmentId, AppraisalReportStatus.ACCEPTED))
                .thenReturn(true);
        when(reviewRepository.existsByAssignmentId(assignmentId)).thenReturn(false);
    }

    private AppraisalReview buildReview() {
        AppraisalReview review = new AppraisalReview(
                assignmentId, sellerId, appraiserId,
                5, 4, 5, 5, 4, "Excellent", true);
        ReflectionTestUtils.setField(review, "id", UUID.randomUUID());
        return review;
    }

    private AppraisalReviewResponse buildResponse(AppraisalReview review) {
        return new AppraisalReviewResponse(
                review.getId(), assignmentId, sellerId, appraiserId,
                5, 4, 5, 5, 4, "Excellent", true, Instant.now());
    }
}
