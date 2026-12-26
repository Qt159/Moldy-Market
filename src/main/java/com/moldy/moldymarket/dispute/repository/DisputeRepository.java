package com.moldy.moldymarket.dispute.repository;

import com.moldy.moldymarket.dispute.entity.DisputeRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DisputeRepository extends JpaRepository<DisputeRequest, UUID> {

    Optional<DisputeRequest> findByOrderId(UUID orderId);

    @Query("""
            select d.orderId from DisputeRequest d where d.orderId in :ids
            and d.status <> com.moldy.moldymarket.dispute.enums.DisputeStatus.CANCELLED
            """)
    List<UUID> findBlockingOrderIds(@Param("ids") Collection<UUID> ids);

    @Query("select d.orderId from DisputeRequest d where d.id = :id")
    Optional<UUID> findOrderIdByDisputeId(@Param("id") UUID id);

    @Query("""
        select d from DisputeRequest d
        where d.buyerId = :buyerId
""")
    List<DisputeRequest> findAllDisputeByBuyerId(@Param("buyerId") UUID buyerId);

    @Query("""
        select d from DisputeRequest d
        where d.sellerId = :sellerId
""")
    List<DisputeRequest> findAllDisputeBySellerId(@Param("sellerId") UUID sellerId);

}
