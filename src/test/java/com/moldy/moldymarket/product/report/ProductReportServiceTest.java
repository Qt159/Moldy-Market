package com.moldy.moldymarket.product.report;

import com.moldy.moldymarket.adminaudit.AdminAuditService;
import com.moldy.moldymarket.adminaudit.AdminAuditEntry.Action;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.product.dto.RemoveProductRequest;
import com.moldy.moldymarket.product.service.ProductService;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.Authentication;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductReportServiceTest {
    @Mock ProductReportRepository reports;
    @Mock ProductRepository products;
    @Mock ProductService productService;
    @Mock StoreAccessGuard storeAccess;
    @Mock CurrentUser currentUser;
    @Mock AdminAuditService audit;
    @Mock Authentication authentication;
    @InjectMocks ProductReportService service;

    @Test
    void aRejectedRemovalLeavesTheReportPending() {
        var report = new ProductReport(UUID.randomUUID(), "Listing", UUID.randomUUID(),
                ProductReport.Reason.MISLEADING, null);
        UUID reportId = UUID.randomUUID();
        var request = new ProductReportService.Decision(ProductReport.Status.REMOVED, "Verified");
        when(reports.findForUpdate(reportId)).thenReturn(Optional.of(report));
        when(productService.removeProduct(authentication, report.getProductId(), new RemoveProductRequest("Verified")))
                .thenThrow(new AppException(ErrorCode.PRODUCT_RESERVED));

        assertThatThrownBy(() -> service.resolve(authentication, reportId, request))
                .isInstanceOfSatisfying(AppException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PRODUCT_RESERVED));

        assertThat(report.getStatus()).isEqualTo(ProductReport.Status.PENDING);
        verifyNoInteractions(audit);
    }

    @Test
    void dismissingRecordsTheDecisionAndPreventsASecondResolution() {
        var report = new ProductReport(UUID.randomUUID(), "Listing", UUID.randomUUID(),
                ProductReport.Reason.SPAM, "Duplicate");
        UUID reportId = UUID.randomUUID();
        var request = new ProductReportService.Decision(ProductReport.Status.DISMISSED, "Reviewed");
        when(reports.findForUpdate(reportId)).thenReturn(Optional.of(report));

        var result = service.resolve(authentication, reportId, request);

        assertThat(result.status()).isEqualTo(ProductReport.Status.DISMISSED);
        assertThat(result.resolution()).isEqualTo("Reviewed");
        assertThat(result.resolvedAt()).isNotNull();
        assertThatThrownBy(() -> service.resolve(authentication, reportId, request))
                .isInstanceOfSatisfying(AppException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PRODUCT_REPORT_RESOLVED));
        verify(audit).record(Action.PRODUCT_REPORT_DISMISS, reportId,
                ProductReport.Status.PENDING, ProductReport.Status.DISMISSED);
        verifyNoInteractions(productService);
    }
}
