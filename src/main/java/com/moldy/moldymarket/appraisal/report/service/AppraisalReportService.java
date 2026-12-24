package com.moldy.moldymarket.appraisal.report.service;

import com.moldy.moldymarket.appraisal.assignment.entity.AppraisalAssignment;
import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalAssignmentStatus;
import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.appraisal.report.dto.request.SubmitAppraisalReportDto;
import com.moldy.moldymarket.appraisal.report.dto.response.AppraisalReportResponse;
import com.moldy.moldymarket.appraisal.report.entity.AppraisalReport;
import com.moldy.moldymarket.appraisal.report.event.AppraisalReportSubmittedEvent;
import com.moldy.moldymarket.appraisal.report.enums.AppraisalReportStatus;
import com.moldy.moldymarket.appraisal.report.mapper.AppraisalReportMapper;
import com.moldy.moldymarket.appraisal.report.repository.AppraisalReportRepository;
import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequest;
import com.moldy.moldymarket.appraisal.request.repository.AppraisalRequestRepository;
import com.moldy.moldymarket.appraisal.request.service.AppraisalRequestService;
import com.moldy.moldymarket.appraiser.repository.AppraiserRepository;
import com.moldy.moldymarket.commission.service.AppraiserCommissionService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AppraisalReportService {

    private static final int MAX_REJECTIONS = 3;

    private final AppraisalReportRepository reportRepository;
    private final AppraisalAssignmentRepository assignmentRepository;
    private final AppraisalRequestRepository requestRepository;
    private final AppraisalReportMapper reportMapper;
    private final ApplicationEventPublisher events;
    private final FileStorageService fileStorageService;
    private final ProductRepository productRepository;
    private final AppraisalRequestService requestService;
    private final AppraiserRepository appraiserRepository;
    private final AppraiserCommissionService commissionService;

    
    @Transactional
    public AppraisalReportResponse submit(
            UUID assignmentId,
            UUID appraiserId,
            SubmitAppraisalReportDto dto) {
        AppraisalAssignment assignment =
                findAssignmentForUpdate(assignmentId);

        validateAppraiser(assignment, appraiserId);
        validateAssignmentInProgress(assignment);
        validateRejectionLimit(assignment);

        AppraisalRequest request = requestRepository.findByIdForUpdate(assignment.getAppraisalRequestId())
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND, "Appraisal request not found"));
        Product pendingListing = productRepository.findByIdForUpdate(request.getListingId())
                .filter(product -> product.getStatus() == ProductStatus.PENDING_APPRAISAL)
                .orElse(null);
        if (pendingListing != null && !requestRepository.canAppraise(request.getId(), appraiserId)) {
            throw new AccessDeniedException("The appraiser cannot appraise this listing");
        }
        if (pendingListing != null && (dto.assessedValue().compareTo(BigDecimal.valueOf(1_000_000_000L)) > 0
                || dto.assessedValue().stripTrailingZeros().scale() > 2)) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "The proposed price must be valid for a listing");
        }
        BigDecimal expectedPrice = request.getExpectedPrice();
        if (expectedPrice != null && expectedPrice.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal maxReasonable = expectedPrice.multiply(BigDecimal.valueOf(5));
            BigDecimal minReasonable = expectedPrice.multiply(new BigDecimal("0.20"));
            boolean isOutlier = dto.assessedValue().compareTo(maxReasonable) > 0
                    || dto.assessedValue().compareTo(minReasonable) < 0;
            if (isOutlier && !Boolean.TRUE.equals(dto.confirmOutlierPrice())) {
                throw new AppException(ErrorCode.INVALID_REQUEST,
                        "Assessed value deviates drastically from expected price and requires explicit confirmation");
            }
        }

        if (dto.mediaFileIds() != null && !dto.mediaFileIds().isEmpty()
                && ((dto.imageUrls() != null && !dto.imageUrls().isEmpty())
                || (dto.documentUrls() != null && !dto.documentUrls().isEmpty()))) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Use mediaFileIds instead of legacy media URLs");
        }
        List<UUID> mediaIds = dto.mediaFileIds() == null ? List.of() : dto.mediaFileIds();
        fileStorageService.validateAndLinkFiles(mediaIds, appraiserId, FilePurpose.APPRAISAL_EVIDENCE);

        if (reportRepository.existsByAssignmentIdAndStatus(
                assignmentId,
                AppraisalReportStatus.SUBMITTED)) {
            throw new AppException(ErrorCode.DATA_CONFLICT,
                    "A submitted report is awaiting seller review");
        }

        int revisionNumber = reportRepository
                .findFirstByAssignmentIdOrderByRevisionNumberDesc(assignmentId)
                .map(report -> report.getRevisionNumber() + 1)
                .orElse(1);

        AppraisalReport report = reportMapper.toEntity(
                dto,
                assignmentId,
                appraiserId,
                revisionNumber
        );

        AppraisalReport saved = reportRepository.save(report);
        saved.setMediaFileIds(mediaIds);
        events.publishEvent(new AppraisalReportSubmittedEvent(
                saved.getId(), assignment.getId(), assignment.getSellerId(),
                assignment.getAppraiserId()));
        return withMedia(reportMapper.toResponse(saved), saved);
    }

    // Seller đồng ý report.
    @Transactional
    public AppraisalReportResponse accept(UUID reportId, UUID sellerId) {
        AppraisalReport report = findReportForUpdate(reportId);

        AppraisalAssignment assignment = findAssignmentForUpdate(report.getAssignmentId());

        validateSeller(assignment, sellerId);
        validateAssignmentInProgress(assignment);
        validateSubmittedReport(report);

        report.accept();
        assignment.complete();

        AppraisalRequest request = findRequestForUpdate(assignment);
        Product listing = findPendingListing(request);

        // Fetch appraiser profile once — used for both listing publishing and counter update.
        var appraiser = appraiserRepository.findByUserIdForUpdate(report.getAppraiserId())
                .orElseThrow(() -> new AppException(ErrorCode.APPRAISER_NOT_FOUND));

        if (listing != null) {
            if (!requestRepository.canAppraise(request.getId(), report.getAppraiserId())) {
                throw new AppException(ErrorCode.DATA_CONFLICT, "The appraiser is no longer eligible for this listing");
            }
            listing.publishAfterAppraisal(report.getAssessedValue(), appraiser.getId());
        }

        // Increment completed appraisals counter.
        appraiser.recordCompletedAppraisal();

        // Create commission record when a service fee was agreed (direct-claim = 0, skip).
        if (assignment.getAgreedFee().compareTo(BigDecimal.ZERO) > 0) {
            commissionService.createCommission(assignment.getId());
        }

        request.complete();

        return withMedia(reportMapper.toResponse(report), report);
    }

    //Seller reject
    @Transactional
    public AppraisalReportResponse reject(UUID reportId, UUID sellerId, String rejectionReason) {
        AppraisalReport report = findReportForUpdate(reportId);

        AppraisalAssignment assignment =findAssignmentForUpdate(report.getAssignmentId());

        validateSeller(assignment, sellerId);
        validateAssignmentInProgress(assignment);
        validateSubmittedReport(report);
        validateRejectionLimit(assignment);

        report.reject(rejectionReason);
        assignment.incrementRejectionCount();
        AppraisalRequest request = findRequestForUpdate(assignment);
        Product listing = findPendingListing(request);
        if (listing != null) {
            assignment.cancel();
            requestService.requeueAfterRejection(request, listing);
        } else if (assignment.getRejectionCount() >= MAX_REJECTIONS) {
            assignment.cancel();
            request.cancel();
        }

        return withMedia(reportMapper.toResponse(report), report);
    }


    public List<AppraisalReportResponse> getHistory(UUID assignmentId, UUID userId) {
        AppraisalAssignment assignment = findAssignmentById(assignmentId);

        validateParticipant(assignment, userId);

        return reportRepository
                .findAllByAssignmentIdOrderByRevisionNumberDesc(assignmentId)
                .stream()
                .map(report -> withMedia(reportMapper.toResponse(report), report))
                .toList();
    }

    
    public AppraisalReportResponse getById(UUID reportId, UUID userId) {
        AppraisalReport report = findReportById(reportId);
        AppraisalAssignment assignment =
                findAssignmentById(report.getAssignmentId());

        validateParticipant(assignment, userId);

        return withMedia(reportMapper.toResponse(report), report);
    }

    private AppraisalAssignment findAssignmentForUpdate(UUID assignmentId) {
        return assignmentRepository.findByIdForUpdate(assignmentId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Appraisal assignment not found"));
    }

    private AppraisalAssignment findAssignmentById(UUID assignmentId) {
        return assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Appraisal assignment not found"));
    }

    private AppraisalReport findReportById(UUID reportId) {
        return reportRepository.findById(reportId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Appraisal report not found"));
    }

    private AppraisalReport findReportForUpdate(UUID reportId) {
        return reportRepository.findByIdForUpdate(reportId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private AppraisalRequest findRequestForUpdate(AppraisalAssignment assignment) {
        return requestRepository.findByIdForUpdate(assignment.getAppraisalRequestId())
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private Product findPendingListing(AppraisalRequest request) {
        return productRepository.findByIdForUpdate(request.getListingId())
                .filter(product -> product.getStatus() == ProductStatus.PENDING_APPRAISAL)
                .orElse(null);
    }

    private void validateAppraiser(
            AppraisalAssignment assignment, UUID appraiserId) {
        if (!assignment.getAppraiserId().equals(appraiserId)) {
            throw new AccessDeniedException(
                    "You are not the assigned appraiser");
        }
    }

    private void validateSeller(AppraisalAssignment assignment, UUID sellerId) {
        if (!requestService.isSellerSide(assignment.getAppraisalRequestId(), sellerId)) {
            throw new AccessDeniedException(
                    "You are not the owner of this assignment");
        }
    }

    private void validateParticipant(AppraisalAssignment assignment, UUID userId) {
        boolean isAppraiser = assignment.getAppraiserId().equals(userId);

        if (!isAppraiser && !requestService.isSellerSide(assignment.getAppraisalRequestId(), userId)) {
            throw new AccessDeniedException(
                    "You are not allowed to access this report");
        }
    }

    private void validateAssignmentInProgress(AppraisalAssignment assignment) {
        if (assignment.getStatus() != AppraisalAssignmentStatus.IN_PROGRESS) {
            throw new AppException(ErrorCode.DATA_CONFLICT,
                    "Assignment must be in progress");
        }
    }

    private void validateSubmittedReport(AppraisalReport report) {
        if (report.getStatus() != AppraisalReportStatus.SUBMITTED) {
            throw new AppException(ErrorCode.DATA_CONFLICT,
                    "Only submitted reports can be reviewed");
        }
    }

    private void validateRejectionLimit(AppraisalAssignment assignment) {
        if (assignment.getRejectionCount() >= MAX_REJECTIONS) {
            throw new AppException(ErrorCode.DATA_CONFLICT,
                    "The maximum number of report rejections has been reached");
        }
    }

    private AppraisalReportResponse withMedia(AppraisalReportResponse response, AppraisalReport report) {
        var media = fileStorageService.getMediaViews(report.getMediaFileIds());
        return new AppraisalReportResponse(response.id(), response.assignmentId(), response.appraiserId(),
                response.revisionNumber(), response.description(), response.conditionAssessment(),
                response.assessedValue(), response.imageUrls(), response.documentUrls(), response.status(),
                response.rejectionReason(), response.submittedAt(), response.reviewedAt(), report.getMediaFileIds(),
                media == null ? List.of() : media);
    }
}
