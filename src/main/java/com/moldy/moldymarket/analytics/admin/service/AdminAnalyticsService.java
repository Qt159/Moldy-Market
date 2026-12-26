package com.moldy.moldymarket.analytics.admin.service;

import com.moldy.moldymarket.analytics.admin.dto.AdminAnalyticsOverviewResponse;
import com.moldy.moldymarket.analytics.admin.dto.AdminAnalyticsOverviewResponse.*;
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
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminAnalyticsService {

    static final ZoneId ZONE_ID = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final int DEFAULT_RANGE_DAYS = 30;
    private static final int MAX_RANGE_DAYS = 366;
    private static final int TOP_LIMIT = 5;

    private static final Set<OrderStatus> GMV_ELIGIBLE_STATUSES = EnumSet.of(
            OrderStatus.PENDING_CONFIRMED,
            OrderStatus.CONFIRMED,
            OrderStatus.SHIPPING,
            OrderStatus.DELIVERED,
            OrderStatus.COMPLETED,
            OrderStatus.DISPUTED,
            OrderStatus.REFUNDED
    );

    private final AdminAnalyticsRepository analyticsRepository;

    public AdminAnalyticsOverviewResponse getOverview(LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(ZONE_ID);
        LocalDate effectiveTo = to != null ? to : today;
        LocalDate effectiveFrom = from != null ? from : effectiveTo.minusDays(DEFAULT_RANGE_DAYS - 1L);

        if (effectiveFrom.isAfter(effectiveTo)) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "From date must not be after to date");
        }
        long inclusiveDays = ChronoUnit.DAYS.between(effectiveFrom, effectiveTo) + 1;
        if (inclusiveDays > MAX_RANGE_DAYS) {
            throw new AppException(
                    ErrorCode.INVALID_REQUEST,
                    "Date range must not exceed " + MAX_RANGE_DAYS + " days"
            );
        }

        Instant fromInstant = effectiveFrom.atStartOfDay(ZONE_ID).toInstant();
        Instant toInstant = effectiveTo.plusDays(1).atStartOfDay(ZONE_ID).toInstant();

        List<OrderMetricRow> createdOrders = analyticsRepository.findOrdersCreatedInRange(fromInstant, toInstant);
        List<CompletedOrderRow> completedOrders = analyticsRepository.findCompletedOrdersInRange(
                OrderStatus.COMPLETED, fromInstant, toInstant);

        Map<LocalDate, DailyAccumulator> dailyMap = new LinkedHashMap<>();
        for (LocalDate cursor = effectiveFrom; !cursor.isAfter(effectiveTo); cursor = cursor.plusDays(1)) {
            dailyMap.put(cursor, new DailyAccumulator());
        }

        BigDecimal gmv = BigDecimal.ZERO;
        long cancelledOrders = 0;
        long disputedOrRefundedOrders = 0;
        Map<OrderStatus, StatusAccumulator> statusMap = new EnumMap<>(OrderStatus.class);
        Set<UUID> gmvCheckoutGroupIds = new LinkedHashSet<>();

        for (OrderMetricRow order : createdOrders) {
            BigDecimal amount = zeroIfNull(order.totalAmount());
            statusMap.computeIfAbsent(order.status(), key -> new StatusAccumulator()).add(amount);

            if (order.status() == OrderStatus.CANCELLED || order.status() == OrderStatus.EXPIRED) {
                cancelledOrders++;
            }
            if (order.status() == OrderStatus.DISPUTED || order.status() == OrderStatus.REFUNDED) {
                disputedOrRefundedOrders++;
            }

            LocalDate createdDate = toLocalDate(order.createdAt());
            DailyAccumulator bucket = dailyMap.get(createdDate);
            if (bucket != null) {
                bucket.orderCount++;
                if (GMV_ELIGIBLE_STATUSES.contains(order.status())) {
                    bucket.gmv = bucket.gmv.add(amount);
                }
            }

            if (GMV_ELIGIBLE_STATUSES.contains(order.status())) {
                gmv = gmv.add(amount);
                if (order.checkoutGroupId() != null) {
                    gmvCheckoutGroupIds.add(order.checkoutGroupId());
                }
            }
        }

        BigDecimal completedRevenue = BigDecimal.ZERO;
        for (CompletedOrderRow order : completedOrders) {
            BigDecimal netRevenue = netRevenue(order.totalAmount(), order.shippingFee());
            completedRevenue = completedRevenue.add(netRevenue);

            Instant effectiveTime = order.completedAt() != null ? order.completedAt() : order.createdAt();
            DailyAccumulator bucket = dailyMap.get(toLocalDate(effectiveTime));
            if (bucket != null) {
                bucket.completedRevenue = bucket.completedRevenue.add(netRevenue);
                bucket.completedOrderCount++;
            }
        }

        BigDecimal averageOrderValue = completedOrders.isEmpty()
                ? BigDecimal.ZERO
                : completedRevenue.divide(BigDecimal.valueOf(completedOrders.size()), 0, RoundingMode.HALF_UP);

        BigDecimal platformFeeRevenue = zeroIfNull(analyticsRepository.sumSettledOrderFundsFeesInRange(
                List.of(OrderFunds.State.CAPTURED, OrderFunds.State.BANK_TRANSFER_COMPLETED,
                        OrderFunds.State.BANK_ACCOUNT_INVALID),
                fromInstant, toInstant));

        long activeUsers = analyticsRepository.countUsersByStatus(UserStatus.ACTIVE);
        long newUsersInRange = analyticsRepository.countUsersCreatedInRange(fromInstant, toInstant);
        long activeStores = analyticsRepository.countStoresByStatus(StoreStatus.ACTIVE);
        long activeProducts = analyticsRepository.countProductsByStatus(ProductStatus.ACTIVE);

        Summary summary = new Summary(
                gmv,
                completedRevenue,
                platformFeeRevenue,
                averageOrderValue,
                createdOrders.size(),
                completedOrders.size(),
                cancelledOrders,
                disputedOrRefundedOrders,
                activeUsers,
                newUsersInRange,
                activeStores,
                activeProducts
        );

        FinanceSnapshot finance = buildFinanceSnapshot(
                analyticsRepository.aggregateOrderFundsByStateAndOrderStatus(),
                analyticsRepository.aggregateWithdrawalsByStatus()
        );

        List<DailyTrendPoint> dailyTrend = dailyMap.entrySet().stream()
                .map(entry -> new DailyTrendPoint(
                        entry.getKey(),
                        entry.getValue().gmv,
                        entry.getValue().completedRevenue,
                        entry.getValue().orderCount,
                        entry.getValue().completedOrderCount
                ))
                .toList();

        List<OrderStatusBreakdown> orderStatusBreakdown = statusMap.entrySet().stream()
                .map(entry -> new OrderStatusBreakdown(
                        entry.getKey(),
                        entry.getValue().count,
                        entry.getValue().amount
                ))
                .toList();

        List<PaymentMethodBreakdown> paymentMethodBreakdown = buildPaymentBreakdown(
                createdOrders, gmvCheckoutGroupIds);

        PageRequest topPage = PageRequest.of(0, TOP_LIMIT);
        List<TopCategoryMetric> topCategories = analyticsRepository
                .findTopCategoriesInRange(OrderStatus.COMPLETED, fromInstant, toInstant, topPage)
                .stream()
                .map(row -> new TopCategoryMetric(
                        row.categoryId(),
                        row.categoryName(),
                        row.orderCount(),
                        zeroIfNull(row.revenue())
                ))
                .toList();

        List<TopStoreMetric> topStores = analyticsRepository
                .findTopStoresInRange(OrderStatus.COMPLETED, fromInstant, toInstant, topPage)
                .stream()
                .map(row -> new TopStoreMetric(
                        row.storeId(),
                        row.storeName(),
                        row.orderCount(),
                        zeroIfNull(row.revenue())
                ))
                .toList();

        return new AdminAnalyticsOverviewResponse(
                new DateRange(effectiveFrom, effectiveTo),
                summary,
                finance,
                dailyTrend,
                orderStatusBreakdown,
                paymentMethodBreakdown,
                topCategories,
                topStores
        );
    }

    private List<PaymentMethodBreakdown> buildPaymentBreakdown(
            List<OrderMetricRow> createdOrders,
            Set<UUID> gmvCheckoutGroupIds
    ) {
        if (gmvCheckoutGroupIds.isEmpty()) {
            return List.of();
        }

        Map<UUID, PaymentMethod> methodByGroup = new HashMap<>();
        for (PaymentMethodRow payment : analyticsRepository.findPaymentsByCheckoutGroupIds(gmvCheckoutGroupIds)) {
            methodByGroup.putIfAbsent(payment.checkoutGroupId(), payment.method());
        }

        Map<PaymentMethod, StatusAccumulator> paymentMap = new EnumMap<>(PaymentMethod.class);
        for (OrderMetricRow order : createdOrders) {
            if (!GMV_ELIGIBLE_STATUSES.contains(order.status()) || order.checkoutGroupId() == null) {
                continue;
            }
            PaymentMethod method = methodByGroup.get(order.checkoutGroupId());
            if (method != null) {
                paymentMap.computeIfAbsent(method, key -> new StatusAccumulator())
                        .add(zeroIfNull(order.totalAmount()));
            }
        }

        return paymentMap.entrySet().stream()
                .map(entry -> new PaymentMethodBreakdown(
                        entry.getKey(),
                        entry.getValue().count,
                        entry.getValue().amount
                ))
                .toList();
    }

    private FinanceSnapshot buildFinanceSnapshot(
            List<OrderFundsAggregateRow> orderFundsRows,
            List<WithdrawalAggregateRow> withdrawalRows
    ) {
        BigDecimal escrowHeldAmount = BigDecimal.ZERO;
        long escrowHeldCount = 0;
        BigDecimal escrowDisputedAmount = BigDecimal.ZERO;
        long escrowDisputedCount = 0;
        BigDecimal walletPayoutAmount = BigDecimal.ZERO;
        BigDecimal completedBankTransferAmount = BigDecimal.ZERO;
        BigDecimal pendingBankTransferAmount = BigDecimal.ZERO;
        long pendingBankTransferCount = 0;
        BigDecimal escrowReleasedAmount = BigDecimal.ZERO;

        for (OrderFundsAggregateRow row : orderFundsRows) {
            if (row.state() == OrderFunds.State.HELD) {
                if (row.orderStatus() == OrderStatus.DISPUTED) {
                    escrowDisputedAmount = escrowDisputedAmount.add(zeroIfNull(row.buyerPaidAmount()));
                    escrowDisputedCount += row.count();
                } else {
                    escrowHeldAmount = escrowHeldAmount.add(zeroIfNull(row.sellerPayoutAmount()));
                    escrowHeldCount += row.count();
                }
            } else if (row.state() == OrderFunds.State.CAPTURED || row.state() == OrderFunds.State.BANK_ACCOUNT_INVALID) {
                walletPayoutAmount = walletPayoutAmount.add(zeroIfNull(row.sellerPayoutAmount()));
            } else if (row.state() == OrderFunds.State.BANK_TRANSFER_COMPLETED) {
                completedBankTransferAmount = completedBankTransferAmount.add(zeroIfNull(row.sellerPayoutAmount()));
            } else if (row.state() == OrderFunds.State.PENDING_BANK_TRANSFER) {
                pendingBankTransferAmount = pendingBankTransferAmount.add(zeroIfNull(row.sellerPayoutAmount()));
                pendingBankTransferCount += row.count();
            } else if (row.state() == OrderFunds.State.REFUNDED) {
                escrowReleasedAmount = escrowReleasedAmount.add(zeroIfNull(row.buyerPaidAmount()));
            }
        }

        BigDecimal pendingWithdrawalAmount = BigDecimal.ZERO;
        long pendingWithdrawalCount = 0;
        BigDecimal completedWithdrawalAmount = BigDecimal.ZERO;

        for (WithdrawalAggregateRow row : withdrawalRows) {
            if (row.status() == WithdrawalStatus.REQUESTED || row.status() == WithdrawalStatus.PROCESSING) {
                pendingWithdrawalAmount = pendingWithdrawalAmount.add(zeroIfNull(row.amount()));
                pendingWithdrawalCount += row.count();
            } else if (row.status() == WithdrawalStatus.COMPLETED) {
                completedWithdrawalAmount = zeroIfNull(row.amount());
            }
        }

        return new FinanceSnapshot(
                escrowHeldAmount,
                escrowHeldCount,
                escrowDisputedAmount,
                escrowDisputedCount,
                walletPayoutAmount.add(completedBankTransferAmount),
                walletPayoutAmount,
                completedBankTransferAmount,
                pendingBankTransferAmount,
                pendingBankTransferCount,
                escrowReleasedAmount,
                pendingWithdrawalAmount,
                pendingWithdrawalCount,
                completedWithdrawalAmount
        );
    }

    private static LocalDate toLocalDate(Instant instant) {
        return instant.atZone(ZONE_ID).toLocalDate();
    }

    private static BigDecimal netRevenue(BigDecimal totalAmount, BigDecimal shippingFee) {
        BigDecimal net = zeroIfNull(totalAmount).subtract(zeroIfNull(shippingFee));
        return net.compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO : net;
    }

    private static BigDecimal zeroIfNull(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private static final class DailyAccumulator {
        BigDecimal gmv = BigDecimal.ZERO;
        BigDecimal completedRevenue = BigDecimal.ZERO;
        long orderCount = 0;
        long completedOrderCount = 0;
    }

    private static final class StatusAccumulator {
        long count = 0;
        BigDecimal amount = BigDecimal.ZERO;

        void add(BigDecimal value) {
            this.count++;
            this.amount = this.amount.add(value);
        }
    }
}
