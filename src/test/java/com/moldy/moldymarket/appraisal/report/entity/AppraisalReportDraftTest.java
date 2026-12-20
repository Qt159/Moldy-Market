package com.moldy.moldymarket.appraisal.report.entity;

import com.moldy.moldymarket.appraisal.report.dto.request.SubmitAppraisalReportDto;
import com.moldy.moldymarket.appraisal.report.enums.AppraisalReportStatus;
import com.moldy.moldymarket.common.exception.AppException;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppraisalReportDraftTest {
    @Test
    void draftCanBeUpdatedAndSubmittedButFinalReportCannotBeModified() {
        var report = new AppraisalReport(UUID.randomUUID(), UUID.randomUUID(), 1);
        assertThat(report.getStatus()).isEqualTo(AppraisalReportStatus.DRAFT);
        report.updateDraft(new SubmitAppraisalReportDto("draft notes", "draft condition",
                BigDecimal.TEN, List.of(), List.of()));
        assertThat(report.getDescription()).isEqualTo("draft notes");

        report.submitDraft();
        assertThat(report.getStatus()).isEqualTo(AppraisalReportStatus.SUBMITTED);
        assertThat(report.getSubmittedAt()).isNotNull();
        assertThatThrownBy(() -> report.updateDraft(new SubmitAppraisalReportDto(
                "changed", "changed", BigDecimal.ONE, List.of(), List.of())))
                .isInstanceOf(IllegalStateException.class);

        report.accept();
        assertThat(report.getStatus()).isEqualTo(AppraisalReportStatus.ACCEPTED);
        assertThatThrownBy(report::submitDraft).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void incompleteInspectionCannotBeSubmitted() {
        var dto = new SubmitAppraisalReportDto("legacy description", "legacy condition",
                BigDecimal.TEN, List.of(), List.of());
        assertThatThrownBy(dto::validateForSubmission).isInstanceOf(AppException.class);
    }
}
