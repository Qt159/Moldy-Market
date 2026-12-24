package com.moldy.moldymarket.appraisal.report.entity;

import com.moldy.moldymarket.appraisal.report.dto.request.SubmitAppraisalReportDto;
import com.moldy.moldymarket.appraisal.report.enums.AppraisalReportStatus;
import jakarta.validation.Validation;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppraisalReportDraftTest {
    @Test
    void newReportIsSubmittedDirectlyAndReviewIsFinal() {
        var report = new AppraisalReport(UUID.randomUUID(), UUID.randomUUID(), 1,
                "Inspection description", "Condition assessment", BigDecimal.TEN, List.of(), List.of());
        assertThat(report.getStatus()).isEqualTo(AppraisalReportStatus.SUBMITTED);
        assertThat(report.getSubmittedAt()).isNotNull();
        assertThat(report.getDescription()).isEqualTo("Inspection description");

        report.accept();
        assertThat(report.getStatus()).isEqualTo(AppraisalReportStatus.ACCEPTED);
        assertThat(report.getReviewedAt()).isNotNull();
        assertThatThrownBy(report::accept).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> report.reject("changed")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void incompleteInspectionCannotBeSubmitted() {
        var dto = new SubmitAppraisalReportDto("legacy description", "legacy condition",
                BigDecimal.TEN, List.of(), List.of());
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(dto))
                    .extracting(v -> v.getPropertyPath().toString())
                    .containsExactlyInAnyOrder("description", "conditionAssessment");
        }
    }
}
