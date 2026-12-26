package com.moldy.moldymarket.analytics.admin.controller;

import com.moldy.moldymarket.analytics.admin.dto.AdminAnalyticsOverviewResponse;
import com.moldy.moldymarket.analytics.admin.dto.AdminAnalyticsOverviewResponse.*;
import com.moldy.moldymarket.analytics.admin.service.AdminAnalyticsService;
import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.security.PermissionConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.prepost.PreAuthorize;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminAnalyticsControllerTest {

    @Mock
    private AdminAnalyticsService adminAnalyticsService;

    @InjectMocks
    private AdminAnalyticsController controller;

    @Test
    void enforcesAdminRoleAndAnalyticsSystemViewPermission() {
        PreAuthorize annotation = AdminAnalyticsController.class.getAnnotation(PreAuthorize.class);
        assertThat(annotation).isNotNull();
        assertThat(annotation.value())
                .contains("hasRole('ADMIN')")
                .contains(PermissionConstants.ANALYTICS_SYSTEM_VIEW);
    }

    @Test
    void wrapsServiceOverviewInApiResponse() {
        LocalDate from = LocalDate.of(2026, 11, 2);
        LocalDate to = LocalDate.of(2026, 12, 1);
        AdminAnalyticsOverviewResponse payload = new AdminAnalyticsOverviewResponse(
                new DateRange(from, to),
                new Summary(
                        BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                        0, 0, 0, 0, 0, 0, 0, 0
                ),
                new FinanceSnapshot(
                        BigDecimal.ZERO, 0, BigDecimal.ZERO, 0,
                        BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0,
                        BigDecimal.ZERO, BigDecimal.ZERO, 0, BigDecimal.ZERO
                ),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );
        when(adminAnalyticsService.getOverview(from, to)).thenReturn(payload);

        ApiResponse<AdminAnalyticsOverviewResponse> response = controller.getOverview(from, to);

        assertThat(response.success()).isTrue();
        assertThat(response.data()).isEqualTo(payload);
        verify(adminAnalyticsService).getOverview(from, to);
    }
}
