package com.moldy.moldymarket.order.repository;

import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.entity.OrderFunds.State;
import com.moldy.moldymarket.order.enums.OrderStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderFundsRepository extends JpaRepository<OrderFunds, UUID> {

    @Query("""
            select o.id from Order o, OrderFunds f
            where o.id = f.orderId and o.status = :orderStatus and f.state = :fundsState
              and o.returnDeadline <= :cutoff
            order by o.returnDeadline, o.id
            """)
    List<UUID> findDueOrderIds(@Param("orderStatus") OrderStatus orderStatus,
                               @Param("fundsState") State fundsState,
                               @Param("cutoff") Instant cutoff);

    interface SellerBalances {
        BigDecimal getHeldBalance();
        BigDecimal getPendingSettlementBalance();
    }

    // Read both amounts in one statement so a settlement transition cannot be counted twice.
    @Query("""
            select coalesce(sum(case when f.state = HELD then f.sellerPayoutAmount else 0 end), 0) as heldBalance,
                   coalesce(sum(case when f.state = PENDING_BANK_TRANSFER then f.sellerPayoutAmount else 0 end), 0)
                       as pendingSettlementBalance
            from OrderFunds f join Order o on o.id = f.orderId
            left join Store s on s.id = o.storeId
            where ((o.storeId is null and o.sellerId = :recipientId) or s.ownerId = :recipientId)
              and f.state in (HELD, PENDING_BANK_TRANSFER)
            """)
    SellerBalances getSellerBalances(@Param("recipientId") UUID recipientId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select f
            from OrderFunds f
            where f.orderId = :orderId""")
    Optional<OrderFunds> findByOrderIdForUpdate(@Param("orderId") UUID orderId);

    interface PendingSettlement {
        OrderFunds getFunds();
        String getOrderCode();
        UUID getRecipientId();
        Instant getReturnDeadline();
    }

    @Query(value = """
            select f as funds, o.orderCode as orderCode,
                   case when o.storeId is null then o.sellerId else s.ownerId end as recipientId,
                   o.returnDeadline as returnDeadline
            from OrderFunds f join Order o on o.id = f.orderId
            left join Store s on s.id = o.storeId
            where f.state = :state
            order by f.settlementRequestedAt, f.orderId
            """, countQuery = "select count(f) from OrderFunds f where f.state = :state")
    Page<PendingSettlement> findPendingSettlements(@Param("state") State state, Pageable pageable);
}
