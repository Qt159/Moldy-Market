package com.moldy.moldymarket.appraisal.report.service;

import com.moldy.moldymarket.appraisal.assignment.entity.AppraisalAssignment;
import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalAssignmentStatus;
import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.appraisal.report.dto.response.AppraisalReportResponse;
import com.moldy.moldymarket.appraisal.report.entity.AppraisalReport;
import com.moldy.moldymarket.appraisal.report.enums.AppraisalReportStatus;
import com.moldy.moldymarket.appraisal.report.mapper.AppraisalReportMapper;
import com.moldy.moldymarket.appraisal.report.repository.AppraisalReportRepository;
import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequest;
import com.moldy.moldymarket.appraisal.request.repository.AppraisalRequestRepository;
import com.moldy.moldymarket.appraisal.request.service.AppraisalRequestService;
import com.moldy.moldymarket.appraiser.repository.AppraiserRepository;
import com.moldy.moldymarket.category.repository.CategoryRepository;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AppraisalReportAcceptTest {

    @Mock AppraisalReportRepository reportRepository;
    @Mock AppraisalAssignmentRepository assignmentRepository;
    @Mock AppraisalRequestRepository requestRepository;
    @Mock AppraisalReportMapper reportMapper;
    @Mock ApplicationEventPublisher events;
    @Mock FileStorageService fileStorageService;
    @Mock ProductRepository productRepository;
    @Mock AppraisalRequestService requestService;
    @Mock AppraiserRepository appraiserRepository;
    @Mock CategoryRepository categoryRepository;
    @Mock UserRepository userRepository;

    @InjectMocks
    AppraisalReportService reportService;

    private UUID assignmentId;
    private UUID requestId;
    private UUID appraiserId;
    private UUID sellerId;
    private UUID listingId;
    private UUID reportId;

    // Mocked entities (protected no-arg constructors prevent direct instantiation)
    private AppraisalAssignment assignment;
    private AppraisalRequest request;
    private AppraisalReport report;

    @BeforeEach
    void setUp() {
        assignmentId = UUID.randomUUID();
        requestId    = UUID.randomUUID();
        appraiserId  = UUID.randomUUID();
        sellerId     = UUID.randomUUID();
        listingId    = UUID.randomUUID();
        reportId     = UUID.randomUUID();

        assignment = mock(AppraisalAssignment.class);
        lenient().when(assignment.getId()).thenReturn(assignmentId);
        lenient().when(assignment.getAppraisalRequestId()).thenReturn(requestId);
        lenient().when(assignment.getSellerId()).thenReturn(sellerId);
        lenient().when(assignment.getAppraiserId()).thenReturn(appraiserId);
        lenient().when(assignment.getStatus()).thenReturn(AppraisalAssignmentStatus.IN_PROGRESS);
        lenient().when(assignment.getRejectionCount()).thenReturn(0);

        request = mock(AppraisalRequest.class);
        lenient().when(request.getId()).thenReturn(requestId);
        lenient().when(request.getListingId()).thenReturn(listingId);
        lenient().when(request.getSellerId()).thenReturn(sellerId);

        report = new AppraisalReport(assignmentId, appraiserId, 1,
                "Inspection description", "Condition assessment", BigDecimal.TEN, List.of(), List.of());
        ReflectionTestUtils.setField(report, "id", reportId);

        // Common stubs for reportMapper / fileStorage / downstream withMedia() lookups
        lenient().when(reportMapper.toResponse(any(AppraisalReport.class)))
                .thenReturn(minimalResponse(reportId, assignmentId, appraiserId));
        lenient().when(fileStorageService.getMediaViews(any())).thenReturn(List.of());
        lenient().when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        lenient().when(requestRepository.findById(requestId)).thenReturn(Optional.of(request));
        lenient().when(productRepository.findById(listingId)).thenReturn(Optional.empty());
        lenient().when(userRepository.findById(any())).thenReturn(Optional.empty());
    }

    // -------------------------------------------------------------------------
    // first rejection — assignment stays IN_PROGRESS, rejectionCount incremented
    // -------------------------------------------------------------------------
    @Test
    void rejectReport_firstRejection_assignmentStaysInProgress() {
        AtomicInteger rejectionCount = new AtomicInteger(0);
        when(assignment.getRejectionCount()).thenAnswer(inv -> rejectionCount.get());
        doAnswer(inv -> { rejectionCount.incrementAndGet(); return null; })
                .when(assignment).incrementRejectionCount();

        when(reportRepository.findByIdForUpdate(reportId)).thenReturn(Optional.of(report));
        when(assignmentRepository.findByIdForUpdate(assignmentId)).thenReturn(Optional.of(assignment));
        when(requestService.isSellerSide(requestId, sellerId)).thenReturn(true);
        when(requestRepository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));
        when(productRepository.findByIdForUpdate(listingId)).thenReturn(Optional.empty());

        reportService.reject(reportId, sellerId, "Not accurate enough");

        assertThat(rejectionCount.get()).isEqualTo(1);
        // assignment.cancel() must NOT have been called (stays IN_PROGRESS)
        verify(assignment, never()).cancel();
    }

    // -------------------------------------------------------------------------
    // third rejection — assignment.cancel() and request.cancel() both called
    // -------------------------------------------------------------------------
    @Test
    void rejectReport_thirdRejection_cancelsAssignmentAndRequest() {
        // Start at rejectionCount=2; after increment it becomes 3 (= MAX_REJECTIONS)
        AtomicInteger rejectionCount = new AtomicInteger(2);
        when(assignment.getRejectionCount()).thenAnswer(inv -> rejectionCount.get());
        doAnswer(inv -> { rejectionCount.incrementAndGet(); return null; })
                .when(assignment).incrementRejectionCount();

        when(reportRepository.findByIdForUpdate(reportId)).thenReturn(Optional.of(report));
        when(assignmentRepository.findByIdForUpdate(assignmentId)).thenReturn(Optional.of(assignment));
        when(requestService.isSellerSide(requestId, sellerId)).thenReturn(true);
        when(requestRepository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));
        when(productRepository.findByIdForUpdate(listingId)).thenReturn(Optional.empty());

        reportService.reject(reportId, sellerId, "Three strikes");

        verify(assignment, times(1)).cancel();
        verify(request, times(1)).cancel();
    }

    // -------------------------------------------------------------------------
    // PENDING_APPRAISAL listing → requeueAfterRejection called, assignment cancelled
    // -------------------------------------------------------------------------
    @Test
    void rejectReport_pendingAppraisalListing_requeueOnAnyRejection() {
        Product pendingProduct = mock(Product.class);
        when(pendingProduct.getStatus()).thenReturn(ProductStatus.PENDING_APPRAISAL);

        when(reportRepository.findByIdForUpdate(reportId)).thenReturn(Optional.of(report));
        when(assignmentRepository.findByIdForUpdate(assignmentId)).thenReturn(Optional.of(assignment));
        when(requestService.isSellerSide(requestId, sellerId)).thenReturn(true);
        when(requestRepository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));
        when(productRepository.findByIdForUpdate(listingId)).thenReturn(Optional.of(pendingProduct));

        reportService.reject(reportId, sellerId, "Needs revision");

        verify(requestService, times(1)).requeueAfterRejection(request, pendingProduct);
        verify(assignment, times(1)).cancel();
    }

    // -------------------------------------------------------------------------
    // Helper
    // -------------------------------------------------------------------------
    private static AppraisalReportResponse minimalResponse(UUID id, UUID assignmentId, UUID appraiserId) {
        return new AppraisalReportResponse(id, assignmentId, appraiserId, 1,
                null, null, null, List.of(), List.of(),
                AppraisalReportStatus.SUBMITTED, null, null, null);
    }
}
