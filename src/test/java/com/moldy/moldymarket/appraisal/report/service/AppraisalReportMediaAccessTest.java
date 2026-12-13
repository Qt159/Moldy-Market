package com.moldy.moldymarket.appraisal.report.service;

import com.moldy.moldymarket.appraisal.assignment.entity.AppraisalAssignment;
import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.appraisal.report.entity.AppraisalReport;
import com.moldy.moldymarket.appraisal.report.dto.response.AppraisalReportResponse;
import com.moldy.moldymarket.appraisal.report.mapper.AppraisalReportMapper;
import com.moldy.moldymarket.appraisal.report.repository.AppraisalReportRepository;
import com.moldy.moldymarket.appraisal.request.repository.AppraisalRequestRepository;
import com.moldy.moldymarket.appraisal.request.service.AppraisalRequestService;
import com.moldy.moldymarket.common.storage.dto.response.MediaViewResponse;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AppraisalReportMediaAccessTest {
    @Mock AppraisalReportRepository reportRepository;
    @Mock AppraisalAssignmentRepository assignmentRepository;
    @Mock AppraisalRequestRepository requestRepository;
    @Mock AppraisalRequestService requestService;
    @Mock AppraisalReportMapper mapper;
    @Mock ApplicationEventPublisher events;
    @Mock FileStorageService fileStorageService;
    @InjectMocks AppraisalReportService service;

    @Test
    void assignedAppraiserAndSellerCanReadReportMediaButOutsiderCannot() {
        UUID reportId = UUID.randomUUID(), assignmentId = UUID.randomUUID();
        UUID sellerId = UUID.randomUUID(), appraiserId = UUID.randomUUID();
        UUID fileId = UUID.randomUUID();
        AppraisalReport report = new AppraisalReport(assignmentId, appraiserId, 1,
                "Report description", "Condition assessment", BigDecimal.TEN, List.of(), List.of());
        report.setMediaFileIds(List.of(fileId));
        ReflectionTestUtils.setField(report, "id", reportId);
        AppraisalAssignment assignment = mock(AppraisalAssignment.class);
        UUID requestId = UUID.randomUUID();
        when(assignment.getAppraisalRequestId()).thenReturn(requestId);
        when(requestService.isSellerSide(requestId, sellerId)).thenReturn(true);
        when(assignment.getAppraiserId()).thenReturn(appraiserId);
        when(reportRepository.findById(reportId)).thenReturn(Optional.of(report));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(mapper.toResponse(report)).thenReturn(new AppraisalReportResponse(reportId, assignmentId,
                appraiserId, 1, "Report description", "Condition assessment", BigDecimal.TEN,
                List.of(), List.of(), report.getStatus(), null, null, null, List.of(fileId), List.of()));
        var media = new MediaViewResponse(fileId, "IMAGE", "image/png", "proof.png", "https://signed.test/proof", 300);
        when(fileStorageService.getMediaViews(List.of(fileId))).thenReturn(List.of(media));

        assertThat(service.getById(reportId, sellerId).media()).containsExactly(media);
        assertThat(service.getById(reportId, appraiserId).media()).containsExactly(media);
        assertThatThrownBy(() -> service.getById(reportId, UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        verify(fileStorageService, times(2)).getMediaViews(List.of(fileId));
    }
}
