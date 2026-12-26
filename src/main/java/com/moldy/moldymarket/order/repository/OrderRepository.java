package com.moldy.moldymarket.order.repository;

import com.moldy.moldymarket.order.dto.response.AdminOrderSummaryResponse;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.time.Instant;
import org.springframework.data.jpa.repository.Modifying;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrderRepository extends JpaRepository<Order, UUID>, JpaSpecificationExecutor<Order> {
    Page<Order> findBySellerIdAndStoreIdIsNullAndStatus(UUID sellerId, OrderStatus status, Pageable pageable);

    Page<AdminOrderSummaryResponse> findAllProjectedBy(Pageable pageable);

    Page<AdminOrderSummaryResponse> findAllProjectedByStatus(OrderStatus status, Pageable pageable);

    @Query("select distinct o from Order o left join fetch o.orderItems where o.id in :ids")
    List<Order> findAllByIdInWithItems(@Param("ids") Collection<UUID> ids);

    @Query("select o.checkoutGroup.id from Order o where o.id = :id")
    Optional<UUID> findCheckoutGroupIdByOrderId(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    @Query("""
            select o.id from Order o
            where o.status = :status and o.checkoutGroup is not null
              and o.deliveredAt <= :cutoff and o.paidAt <= :cutoff
            order by o.deliveredAt, o.id
            """)
    List<UUID> findDeliveredOrderIdsReadyForCompletion(@Param("status") OrderStatus status,
                                                        @Param("cutoff") Instant cutoff);

    @Query("""
            select o.id from Order o
            where o.status = :status and o.checkoutGroup is not null
              and coalesce(o.paidAt, o.createdAt) <= :cutoff
            order by o.createdAt, o.id
            """)
    List<UUID> findExpiredConfirmations(@Param("status") OrderStatus status, @Param("cutoff") Instant cutoff);

    List<Order> findAllByBuyerIdOrderByCreatedAtDesc(@Param("buyerId") UUID buyerId);

    @Query(value = """
            select distinct o from Order o
            left join fetch o.checkoutGroup
            left join fetch o.orderItems
            where o.storeId = :storeId and (:status is null or o.status = :status)
            """, countQuery = """
            select count(o) from Order o
            where o.storeId = :storeId and (:status is null or o.status = :status)
            """)
    Page<Order> findStoreOrders(@Param("storeId") UUID storeId,
                                @Param("status") OrderStatus status,
                                Pageable pageable);

    @Query(value = """
            select o.id from Order o
            where o.storeId = :storeId
              and (:status is null or o.status = :status)
              and (:fromInstant is null or o.createdAt >= :fromInstant)
              and (:toInstant is null or o.createdAt < :toInstant)
              and (:keywordPattern is null
                   or lower(o.orderCode) like :keywordPattern escape '\\'
                   or lower(o.receiverName) like :keywordPattern escape '\\'
                   or exists (
                       select 1 from OrderItem i
                       where i.order = o and lower(i.productName) like :keywordPattern escape '\\'
                   ))
            """, countQuery = """
            select count(o) from Order o
            where o.storeId = :storeId
              and (:status is null or o.status = :status)
              and (:fromInstant is null or o.createdAt >= :fromInstant)
              and (:toInstant is null or o.createdAt < :toInstant)
              and (:keywordPattern is null
                   or lower(o.orderCode) like :keywordPattern escape '\\'
                   or lower(o.receiverName) like :keywordPattern escape '\\'
                   or exists (
                       select 1 from OrderItem i
                       where i.order = o and lower(i.productName) like :keywordPattern escape '\\'
                   ))
            """)
    Page<UUID> findStoreOrderIdsFiltered(@Param("storeId") UUID storeId,
                                         @Param("status") OrderStatus status,
                                         @Param("keywordPattern") String keywordPattern,
                                         @Param("fromInstant") Instant fromInstant,
                                         @Param("toInstant") Instant toInstant,
                                         Pageable pageable);

    @Query("""
            select distinct o from Order o
            left join fetch o.checkoutGroup
            left join fetch o.orderItems
            where o.id in :ids
            """)
    List<Order> findAllByIdInWithItemsAndCheckoutGroup(@Param("ids") Collection<UUID> ids);

    @Query("""
            select o.status, count(o)
            from Order o
            where o.storeId = :storeId
            group by o.status
            """)
    List<Object[]> countStoreOrdersByStatus(@Param("storeId") UUID storeId);

    long countByBuyerIdAndStatusIn(UUID buyerId, Collection<OrderStatus> statuses);
    long countBySellerIdAndStatusIn(UUID sellerId, Collection<OrderStatus> statuses);

    @Query("""
    select o.id from Order o
    where o.status = com.moldy.moldymarket.order.enums.OrderStatus.PENDING_CONFIRMED
        and (o.sellerId = :userId
             or o.storeId in (select s.id from Store s where s.ownerId = :userId))
        order by o.createdAt    
    
""")
    List<UUID> findPendingConfirmedIdsOfSeller(@Param("userId") UUID userId);

    //admin find all orders on platform (not limited shop), filter by status/ keyword/ day range
    @Query(value = """
            select o.id from Order o
            where (:hasStatus = false or o.status = :status)
              and (:hasFrom = false or o.createdAt >= :fromInstant)
              and (:hasTo = false or o.createdAt < :toInstant)
              and (:hasKeyword = false
                   or lower(o.orderCode) like :keywordPattern
                   or lower(o.receiverName) like :keywordPattern
                   or o.receiverPhone like :keywordPattern
                   or exists (
                       select 1 from OrderItem i
                       where i.order = o and lower(i.productName) like :keywordPattern
                   ))
            """, countQuery = """
            select count(o) from Order o
            where (:hasStatus = false or o.status = :status)
              and (:hasFrom = false or o.createdAt >= :fromInstant)
              and (:hasTo = false or o.createdAt < :toInstant)
              and (:hasKeyword = false
                   or lower(o.orderCode) like :keywordPattern
                   or lower(o.receiverName) like :keywordPattern
                   or o.receiverPhone like :keywordPattern
                   or exists (
                       select 1 from OrderItem i
                       where i.order = o and lower(i.productName) like :keywordPattern
                   ))
    """)
    Page<UUID> findAdminOrderIdsFiltered(@Param("hasStatus") boolean hasStatus,
                                         @Param("status") OrderStatus status,
                                         @Param("hasKeyword") boolean hasKeyword,
                                         @Param("keywordPattern") String keywordPattern,
                                         @Param("hasFrom") boolean hasFrom,
                                         @Param("fromInstant") Instant fromInstant,
                                         @Param("hasTo") boolean hasTo,
                                         @Param("toInstant") Instant toInstant,
                                         Pageable pageable);

}
