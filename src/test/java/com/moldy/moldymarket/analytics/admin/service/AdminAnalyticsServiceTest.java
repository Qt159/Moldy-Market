package com.moldy.moldymarket.analytics.admin.service;

import com.moldy.moldymarket.analytics.admin.dto.AdminAnalyticsOverviewResponse;
import com.moldy.moldymarket.analytics.admin.repository.AdminAnalyticsRepository;
import com.moldy.moldymarket.analytics.admin.repository.AdminAnalyticsRepository.*;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.store.entity.StoreStatus;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.wallet.enums.WithdrawalStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminAnalyticsServiceTest {

    @Mock
    private AdminAnalyticsRepository analyticsRepository;

    @InjectMocks
    private AdminAnalyticsService adminAnalyticsService;

    @Test
    void computesGmvRevenueFinanceZeroFilledDaysAndBreakdowns() {
        LocalDate from = LocalDate.of(2026, 11, 29);
        LocalDate to = LocalDate.of(2026, 12, 1);

        UUID group1 = UUID.randomUUID();
        UUID group2 = UUID.randomUUID();
        UUID group3 = UUID.randomUUID();

        Instant day1 = from.atTime(10, 0).atZone(AdminAnalyticsService.ZONE_ID).toInstant();
        Instant day3 = to.atTime(15, 0).atZone(AdminAnalyticsService.ZONE_ID).toInstant();

        when(analyticsRepository.findOrdersCreatedInRange(any(), any())).thenReturn(List.of(
                new OrderMetricRow(OrderStatus.COMPLETED, new BigDecimal("2030000"), new BigDecimal("30000"), day1, group1),
                new OrderMetricRow(OrderStatus.CONFIRMED, new BigDecimal("1500000"), new BigDecimal("25000"), day3, group2),
                new OrderMetricRow(OrderStatus.CANCELLED, new BigDecimal("500000"), BigDecimal.ZERO, day3, group3)
        ));
        when(analyticsRepository.findCompletedOrdersInRange(eq(OrderStatus.COMPLETED), any(), any()))
                .thenReturn(List.of(
                        new CompletedOrderRow(new BigDecimal("2030000"), new BigDecimal("30000"), day3, day1)
                ));
        when(analyticsRepository.findPaymentsByCheckoutGroupIds(any())).thenReturn(List.of(
                new PaymentMethodRow(group1, PaymentMethod.ONLINE_BANKING, day1),
                new PaymentMethodRow(group1, PaymentMethod.ONLINE_BANKING, day1.minusSeconds(60)),
                new PaymentMethodRow(group2, PaymentMethod.COD, day3)
        ));
        when(analyticsRepository.sumSettledOrderFundsFeesInRange(
                eq(List.of(OrderFunds.State.CAPTURED, OrderFunds.State.BANK_TRANSFER_COMPLETED,
                        OrderFunds.State.BANK_ACCOUNT_INVALID)), any(), any()))
                .thenReturn(new BigDecimal("100000"));
        when(analyticsRepository.countUsersByStatus(UserStatus.ACTIVE)).thenReturn(42L);
        when(analyticsRepository.countUsersCreatedInRange(any(), any())).thenReturn(5L);
        when(analyticsRepository.countStoresByStatus(StoreStatus.ACTIVE)).thenReturn(9L);
        when(analyticsRepository.countProductsByStatus(ProductStatus.ACTIVE)).thenReturn(63L);
        when(analyticsRepository.aggregateOrderFundsByStateAndOrderStatus()).thenReturn(List.of(
                new OrderFundsAggregateRow(OrderFunds.State.HELD, OrderStatus.CONFIRMED, 1L, new BigDecimal("1500000"), new BigDecimal("1500000")),
                new OrderFundsAggregateRow(OrderFunds.State.HELD, OrderStatus.DELIVERED, 1L, new BigDecimal("1500000"), new BigDecimal("1500000")),
                new OrderFundsAggregateRow(OrderFunds.State.HELD, OrderStatus.DISPUTED, 1L, new BigDecimal("750000"), new BigDecimal("750000")),
                new OrderFundsAggregateRow(OrderFunds.State.CAPTURED, OrderStatus.COMPLETED, 4L, new BigDecimal("8000000"), new BigDecimal("7600000")),
                new OrderFundsAggregateRow(OrderFunds.State.BANK_ACCOUNT_INVALID, OrderStatus.COMPLETED, 1L, new BigDecimal("100000"), new BigDecimal("100000")),
                new OrderFundsAggregateRow(OrderFunds.State.PENDING_BANK_TRANSFER, OrderStatus.COMPLETED, 2L, new BigDecimal("305000"), new BigDecimal("300000")),
                new OrderFundsAggregateRow(OrderFunds.State.BANK_TRANSFER_COMPLETED, OrderStatus.COMPLETED, 1L, new BigDecimal("210000"), new BigDecimal("200000")),
                new OrderFundsAggregateRow(OrderFunds.State.REFUNDED, OrderStatus.REFUNDED, 1L, new BigDecimal("500000"), new BigDecimal("500000"))
        ));
        when(analyticsRepository.aggregateWithdrawalsByStatus()).thenReturn(List.of(
                new WithdrawalAggregateRow(WithdrawalStatus.REQUESTED, 2L, new BigDecimal("1200000")),
                new WithdrawalAggregateRow(WithdrawalStatus.PROCESSING, 1L, new BigDecimal("800000")),
                new WithdrawalAggregateRow(WithdrawalStatus.COMPLETED, 3L, new BigDecimal("5500000"))
        ));

        UUID catId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        when(analyticsRepository.findTopCategoriesInRange(eq(OrderStatus.COMPLETED), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(new TopCategoryRow(catId, "Máy ảnh", 1L, new BigDecimal("2000000"))));
        when(analyticsRepository.findTopStoresInRange(eq(OrderStatus.COMPLETED), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(new TopStoreRow(storeId, "Vintage Cam", 1L, new BigDecimal("2000000"))));

        AdminAnalyticsOverviewResponse response = adminAnalyticsService.getOverview(from, to);

        assertThat(response.range().from()).isEqualTo(from);
        assertThat(response.range().to()).isEqualTo(to);

        // Cancelled order excluded from GMV (2,030,000 + 1,500,000 = 3,530,000)
        assertThat(response.summary().gmv()).isEqualByComparingTo("3530000");
        assertThat(response.summary().completedRevenue()).isEqualByComparingTo("2000000");
        assertThat(response.summary().platformFeeRevenue()).isEqualByComparingTo("100000");
        assertThat(response.summary().averageOrderValue()).isEqualByComparingTo("2000000");
        assertThat(response.summary().totalOrders()).isEqualTo(3);
        assertThat(response.summary().completedOrders()).isEqualTo(1);
        assertThat(response.summary().cancelledOrders()).isEqualTo(1);
        assertThat(response.summary().activeUsers()).isEqualTo(42);
        assertThat(response.summary().newUsersInRange()).isEqualTo(5);

        // Finance snapshot combines HELD non-disputed rows and REQUESTED + PROCESSING withdrawals
        assertThat(response.finance().escrowHeldAmount()).isEqualByComparingTo("3000000");
        assertThat(response.finance().escrowHeldCount()).isEqualTo(2);
        assertThat(response.finance().escrowDisputedAmount()).isEqualByComparingTo("750000");
        assertThat(response.finance().escrowDisputedCount()).isEqualTo(1);
        assertThat(response.finance().escrowCapturedAmount()).isEqualByComparingTo("7900000");
        assertThat(response.finance().walletPayoutAmount()).isEqualByComparingTo("7700000");
        assertThat(response.finance().completedBankTransferAmount()).isEqualByComparingTo("200000");
        assertThat(response.finance().pendingBankTransferAmount()).isEqualByComparingTo("300000");
        assertThat(response.finance().pendingBankTransferCount()).isEqualTo(2);
        assertThat(response.finance().escrowReleasedAmount()).isEqualByComparingTo("500000");
        assertThat(response.finance().pendingWithdrawalAmount()).isEqualByComparingTo("2000000");
        assertThat(response.finance().pendingWithdrawalCount()).isEqualTo(3);
        assertThat(response.finance().completedWithdrawalAmount()).isEqualByComparingTo("5500000");

        // Daily trend has continuous 3 days including zero-filled middle day
        assertThat(response.dailyTrend()).hasSize(3);
        assertThat(response.dailyTrend().get(0).date()).isEqualTo(LocalDate.of(2026, 11, 29));
        assertThat(response.dailyTrend().get(0).gmv()).isEqualByComparingTo("2030000");
        assertThat(response.dailyTrend().get(1).date()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(response.dailyTrend().get(1).gmv()).isEqualByComparingTo("0");
        assertThat(response.dailyTrend().get(1).orderCount()).isZero();
        assertThat(response.dailyTrend().get(2).date()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(response.dailyTrend().get(2).completedRevenue()).isEqualByComparingTo("2000000");

        // Duplicate payment row for group1 must not double-count ONLINE_BANKING
        assertThat(response.paymentMethodBreakdown()).hasSize(2);
        assertThat(response.paymentMethodBreakdown())
                .anySatisfy(item -> {
                    assertThat(item.method()).isEqualTo(PaymentMethod.ONLINE_BANKING);
                    assertThat(item.count()).isEqualTo(1);
                    assertThat(item.amount()).isEqualByComparingTo("2030000");
                })
                .anySatisfy(item -> {
                    assertThat(item.method()).isEqualTo(PaymentMethod.COD);
                    assertThat(item.count()).isEqualTo(1);
                    assertThat(item.amount()).isEqualByComparingTo("1500000");
                });

        assertThat(response.topCategories()).hasSize(1);
        assertThat(response.topStores()).hasSize(1);
    }

    @Test
    void rejectsInvertedOrOverlongDateRanges() {
        LocalDate from = LocalDate.of(2026, 12, 5);
        LocalDate to = LocalDate.of(2026, 12, 1);

        assertThatThrownBy(() -> adminAnalyticsService.getOverview(from, to))
                .isInstanceOf(AppException.class)
                .extracting(ex -> ((AppException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_REQUEST);

        assertThatThrownBy(() -> adminAnalyticsService.getOverview(
                LocalDate.of(2025, 1, 1), LocalDate.of(2026, 12, 1)))
                .isInstanceOf(AppException.class)
                .extracting(ex -> ((AppException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_REQUEST);
    }
}
