package com.moldy.moldymarket.appraisal.review.service;

import com.moldy.moldymarket.appraisal.assignment.entity.AppraisalAssignment;
import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalAssignmentStatus;
import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.appraisal.report.enums.AppraisalReportStatus;
import com.moldy.moldymarket.appraisal.report.repository.AppraisalReportRepository;
import com.moldy.moldymarket.appraisal.request.service.AppraisalRequestService;
import com.moldy.moldymarket.appraisal.review.dto.request.CreateAppraisalReviewDto;
import com.moldy.moldymarket.appraisal.review.dto.response.AppraisalReviewResponse;
import com.moldy.moldymarket.appraisal.review.entity.AppraisalReview;
import com.moldy.moldymarket.appraisal.review.mapper.AppraisalReviewMapper;
import com.moldy.moldymarket.appraisal.review.repository.AppraisalReviewRepository;
import com.moldy.moldymarket.appraiser.entity.Appraiser;
import com.moldy.moldymarket.appraiser.enums.AppraiserStatus;
import com.moldy.moldymarket.appraiser.repository.AppraiserRepository;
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
    @Mock AppraiserRepository appraiserRepository;
    @Mock AppraisalAssignmentRepository assignmentRepository;
    @Mock AppraisalReportRepository reportRepository;
    @Mock AppraisalReviewMapper reviewMapper;
    @Mock ApplicationEventPublisher events;
    @Mock AppraisalRequestService requestService;

    @InjectMocks
    AppraisalReviewService reviewService;

    private UUID assignmentId;
    private UUID requestId;
    private UUID appraiserId;
    private UUID sellerId;

    private AppraisalAssignment completedAssignment;
    private CreateAppraisalReviewDto validDto;
    private Appraiser appraiser;

    @BeforeEach
    void setUp() {
        assignmentId = UUID.randomUUID();
        requestId    = UUID.randomUUID();
        appraiserId  = UUID.randomUUID();
        sellerId     = UUID.randomUUID();

        completedAssignment = mock(AppraisalAssignment.class);
        lenient().when(completedAssignment.getId()).thenReturn(assignmentId);
        lenient().when(completedAssignment.getAppraisalRequestId()).thenReturn(requestId);
        lenient().when(completedAssignment.getAppraiserId()).thenReturn(appraiserId);
        lenient().when(completedAssignment.getStatus()).thenReturn(AppraisalAssignmentStatus.COMPLETED);

        validDto = new CreateAppraisalReviewDto(5, 4, 5, 5, 4, "Excellent", true);

        appraiser = new Appraiser(appraiserId);
        ReflectionTestUtils.setField(appraiser, "status", AppraiserStatus.ACTIVE);
    }

    // -------------------------------------------------------------------------
    // Test 1: direct seller can create a review
    // -------------------------------------------------------------------------
    @Test
    void create_allowsSellerDirect() {
        stubSuccessPath(sellerId);

        AppraisalReview savedReview = buildReview();
        AppraisalReviewResponse response = buildResponse(savedReview);
        when(reviewRepository.save(any(AppraisalReview.class))).thenReturn(savedReview);
        when(reviewMapper.toEntity(any(), eq(assignmentId), eq(sellerId), eq(appraiserId)))
                .thenReturn(savedReview);
        when(reviewMapper.toResponse(savedReview)).thenReturn(response);
        when(appraiserRepository.findByUserIdForUpdate(appraiserId)).thenReturn(Optional.of(appraiser));

        AppraisalReviewResponse result = reviewService.create(assignmentId, sellerId, validDto);

        assertThat(result).isNotNull();
        assertThat(result.assignmentId()).isEqualTo(assignmentId);
    }

    // -------------------------------------------------------------------------
    // Test 2: store staff (different userId) accepted by isSellerSide = true
    // -------------------------------------------------------------------------
    @Test
    void create_allowsStoreStaff_whenIsSellerSideReturnsTrue() {
        UUID staffId = UUID.randomUUID();

        when(assignmentRepository.findByIdForUpdate(assignmentId))
                .thenReturn(Optional.of(completedAssignment));
        // staff is treated as seller side
        when(requestService.isSellerSide(requestId, staffId)).thenReturn(true);
        when(reportRepository.existsByAssignmentIdAndStatus(assignmentId, AppraisalReportStatus.ACCEPTED))
                .thenReturn(true);
        when(reviewRepository.existsByAssignmentId(assignmentId)).thenReturn(false);

        AppraisalReview savedReview = buildReview();
        AppraisalReviewResponse response = buildResponse(savedReview);
        when(reviewRepository.save(any(AppraisalReview.class))).thenReturn(savedReview);
        when(reviewMapper.toEntity(any(), eq(assignmentId), eq(staffId), eq(appraiserId)))
                .thenReturn(savedReview);
        when(reviewMapper.toResponse(savedReview)).thenReturn(response);
        when(appraiserRepository.findByUserIdForUpdate(appraiserId)).thenReturn(Optional.of(appraiser));

        AppraisalReviewResponse result = reviewService.create(assignmentId, staffId, validDto);

        assertThat(result).isNotNull();
    }

    // -------------------------------------------------------------------------
    // Test 3: unauthorized user is rejected with FORBIDDEN
    // -------------------------------------------------------------------------
    @Test
    void create_rejectsUnauthorizedUser() {
        UUID unauthorizedUser = UUID.randomUUID();

        when(assignmentRepository.findByIdForUpdate(assignmentId))
                .thenReturn(Optional.of(completedAssignment));
        when(requestService.isSellerSide(requestId, unauthorizedUser)).thenReturn(false);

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
        when(requestService.isSellerSide(requestId, sellerId)).thenReturn(true);

        assertThatThrownBy(() -> reviewService.create(assignmentId, sellerId, validDto))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.DATA_CONFLICT));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private void stubSuccessPath(UUID actorId) {
        when(assignmentRepository.findByIdForUpdate(assignmentId))
                .thenReturn(Optional.of(completedAssignment));
        when(requestService.isSellerSide(requestId, actorId)).thenReturn(true);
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
