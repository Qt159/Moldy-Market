package com.moldy.moldymarket.analytics.admin.dto;

import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record AdminAnalyticsOverviewResponse(
        DateRange range,
        Summary summary,
        FinanceSnapshot finance,
        List<DailyTrendPoint> dailyTrend,
        List<OrderStatusBreakdown> orderStatusBreakdown,
        List<PaymentMethodBreakdown> paymentMethodBreakdown,
        List<TopCategoryMetric> topCategories,
        List<TopStoreMetric> topStores
) {
    public record DateRange(LocalDate from, LocalDate to) {}

    public record Summary(
            BigDecimal gmv,
            BigDecimal completedRevenue,
            BigDecimal platformFeeRevenue,
            BigDecimal averageOrderValue,
            long totalOrders,
            long completedOrders,
            long cancelledOrders,
            long disputedOrRefundedOrders,
            long activeUsers,
            long newUsersInRange,
            long activeStores,
            long activeProducts
    ) {}

    public record FinanceSnapshot(
            BigDecimal escrowHeldAmount,
            long escrowHeldCount,
            BigDecimal escrowDisputedAmount,
            long escrowDisputedCount,
            BigDecimal escrowCapturedAmount,
            BigDecimal walletPayoutAmount,
            BigDecimal completedBankTransferAmount,
            BigDecimal pendingBankTransferAmount,
            long pendingBankTransferCount,
            BigDecimal escrowReleasedAmount,
            BigDecimal pendingWithdrawalAmount,
            long pendingWithdrawalCount,
            BigDecimal completedWithdrawalAmount
    ) {}

    public record DailyTrendPoint(
            LocalDate date,
            BigDecimal gmv,
            BigDecimal completedRevenue,
            long orderCount,
            long completedOrderCount
    ) {}

    public record OrderStatusBreakdown(
            OrderStatus status,
            long count,
            BigDecimal amount
    ) {}

    public record PaymentMethodBreakdown(
            PaymentMethod method,
            long count,
            BigDecimal amount
    ) {}

    public record TopCategoryMetric(
            UUID categoryId,
            String categoryName,
            long orderCount,
            BigDecimal revenue
    ) {}

    public record TopStoreMetric(
            UUID storeId,
            String storeName,
            long orderCount,
            BigDecimal revenue
    ) {}
}
