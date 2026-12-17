package com.moldy.moldymarket.order.repository;

import com.moldy.moldymarket.order.entity.Order;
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

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select f
            from OrderFunds f
            where f.orderId = :orderId""")
    Optional<OrderFunds> findByOrderIdForUpdate(@Param("orderId") UUID orderId);

    Page<OrderFunds> findAllByStateOrderBySettlementRequestedAtAsc(
            State state,
            Pageable pageable);
}
