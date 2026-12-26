package com.moldy.moldymarket.analytics.admin.repository;

import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.store.entity.StoreStatus;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.wallet.enums.WithdrawalStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface AdminAnalyticsRepository extends JpaRepository<Order, UUID> {

    record OrderMetricRow(
            OrderStatus status,
            BigDecimal totalAmount,
            BigDecimal shippingFee,
            Instant createdAt,
            UUID checkoutGroupId
    ) {}

    record CompletedOrderRow(
            BigDecimal totalAmount,
            BigDecimal shippingFee,
            Instant completedAt,
            Instant createdAt
    ) {}

    record PaymentMethodRow(
            UUID checkoutGroupId,
            PaymentMethod method,
            Instant createdAt
    ) {}

    record OrderFundsAggregateRow(
            OrderFunds.State state,
            OrderStatus orderStatus,
            long count,
            BigDecimal buyerPaidAmount,
            BigDecimal sellerPayoutAmount
    ) {}

    record WithdrawalAggregateRow(
            WithdrawalStatus status,
            long count,
            BigDecimal amount
    ) {}

    record TopCategoryRow(
            UUID categoryId,
            String categoryName,
            long orderCount,
            BigDecimal revenue
    ) {}

    record TopStoreRow(
            UUID storeId,
            String storeName,
            long orderCount,
            BigDecimal revenue
    ) {}

    @Query("""
            SELECT new com.moldy.moldymarket.analytics.admin.repository.AdminAnalyticsRepository$OrderMetricRow(
                o.status,
                o.totalAmount,
                o.shippingFee,
                o.createdAt,
                cg.id
            )
            FROM Order o
            LEFT JOIN o.checkoutGroup cg
            WHERE o.createdAt >= :fromInstant
              AND o.createdAt < :toInstant
            """)
    List<OrderMetricRow> findOrdersCreatedInRange(
            @Param("fromInstant") Instant fromInstant,
            @Param("toInstant") Instant toInstant
    );

    @Query("""
            SELECT new com.moldy.moldymarket.analytics.admin.repository.AdminAnalyticsRepository$CompletedOrderRow(
                o.totalAmount,
                o.shippingFee,
                o.completedAt,
                o.createdAt
            )
            FROM Order o
            WHERE o.status = :completedStatus
              AND (
                  (o.completedAt >= :fromInstant AND o.completedAt < :toInstant)
                  OR (o.completedAt IS NULL AND o.createdAt >= :fromInstant AND o.createdAt < :toInstant)
              )
            """)
    List<CompletedOrderRow> findCompletedOrdersInRange(
            @Param("completedStatus") OrderStatus completedStatus,
            @Param("fromInstant") Instant fromInstant,
            @Param("toInstant") Instant toInstant
    );

    @Query("""
            SELECT new com.moldy.moldymarket.analytics.admin.repository.AdminAnalyticsRepository$PaymentMethodRow(
                p.checkoutGroupId,
                p.method,
                p.createdAt
            )
            FROM Payment p
            WHERE p.checkoutGroupId IN :checkoutGroupIds
            ORDER BY p.createdAt DESC
            """)
    List<PaymentMethodRow> findPaymentsByCheckoutGroupIds(
            @Param("checkoutGroupIds") Collection<UUID> checkoutGroupIds
    );

    @Query("""
            SELECT COALESCE(SUM(f.buyerPaidAmount - f.sellerPayoutAmount), 0)
            FROM OrderFunds f
            WHERE f.state IN :settledStates
              AND f.settledAt >= :fromInstant
              AND f.settledAt < :toInstant
            """)
    BigDecimal sumSettledOrderFundsFeesInRange(
            @Param("settledStates") Collection<OrderFunds.State> settledStates,
            @Param("fromInstant") Instant fromInstant,
            @Param("toInstant") Instant toInstant
    );

    @Query("""
            SELECT new com.moldy.moldymarket.analytics.admin.repository.AdminAnalyticsRepository$OrderFundsAggregateRow(
                f.state,
                o.status,
                COUNT(f),
                COALESCE(SUM(f.buyerPaidAmount), 0),
                COALESCE(SUM(f.sellerPayoutAmount), 0)
            )
            FROM OrderFunds f
            JOIN Order o ON o.id = f.orderId
            GROUP BY f.state, o.status
            """)
    List<OrderFundsAggregateRow> aggregateOrderFundsByStateAndOrderStatus();

    @Query("""
            SELECT new com.moldy.moldymarket.analytics.admin.repository.AdminAnalyticsRepository$WithdrawalAggregateRow(
                w.status,
                COUNT(w),
                COALESCE(SUM(w.amount), 0)
            )
            FROM Withdrawal w
            GROUP BY w.status
            """)
    List<WithdrawalAggregateRow> aggregateWithdrawalsByStatus();

    @Query("""
            SELECT COUNT(u)
            FROM User u
            WHERE u.status = :status
            """)
    long countUsersByStatus(@Param("status") UserStatus status);

    @Query("""
            SELECT COUNT(u)
            FROM User u
            WHERE u.createdAt >= :fromInstant
              AND u.createdAt < :toInstant
            """)
    long countUsersCreatedInRange(
            @Param("fromInstant") Instant fromInstant,
            @Param("toInstant") Instant toInstant
    );

    @Query("""
            SELECT COUNT(s)
            FROM Store s
            WHERE s.status = :status
            """)
    long countStoresByStatus(@Param("status") StoreStatus status);

    @Query("""
            SELECT COUNT(p)
            FROM Product p
            WHERE p.status = :status
            """)
    long countProductsByStatus(@Param("status") ProductStatus status);

    @Query("""
            SELECT new com.moldy.moldymarket.analytics.admin.repository.AdminAnalyticsRepository$TopCategoryRow(
                c.id,
                c.name,
                COUNT(DISTINCT o.id),
                COALESCE(SUM(oi.unitPrice * oi.quantity), 0)
            )
            FROM OrderItem oi
            JOIN oi.order o
            JOIN Product p ON p.id = oi.productId
            JOIN Category c ON c.id = p.categoryId
            WHERE o.status = :completedStatus
              AND (
                  (o.completedAt >= :fromInstant AND o.completedAt < :toInstant)
                  OR (o.completedAt IS NULL AND o.createdAt >= :fromInstant AND o.createdAt < :toInstant)
              )
            GROUP BY c.id, c.name
            ORDER BY SUM(oi.unitPrice * oi.quantity) DESC
            """)
    List<TopCategoryRow> findTopCategoriesInRange(
            @Param("completedStatus") OrderStatus completedStatus,
            @Param("fromInstant") Instant fromInstant,
            @Param("toInstant") Instant toInstant,
            Pageable pageable
    );

    @Query("""
            SELECT new com.moldy.moldymarket.analytics.admin.repository.AdminAnalyticsRepository$TopStoreRow(
                s.id,
                s.name,
                COUNT(o.id),
                COALESCE(SUM(o.totalAmount - o.shippingFee), 0)
            )
            FROM Order o
            JOIN Store s ON s.id = o.storeId
            WHERE o.status = :completedStatus
              AND (
                  (o.completedAt >= :fromInstant AND o.completedAt < :toInstant)
                  OR (o.completedAt IS NULL AND o.createdAt >= :fromInstant AND o.createdAt < :toInstant)
              )
            GROUP BY s.id, s.name
            ORDER BY SUM(o.totalAmount - o.shippingFee) DESC
            """)
    List<TopStoreRow> findTopStoresInRange(
            @Param("completedStatus") OrderStatus completedStatus,
            @Param("fromInstant") Instant fromInstant,
            @Param("toInstant") Instant toInstant,
            Pageable pageable
    );
}
