package com.moldy.moldymarket.appraisal.request.repository;

import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AppraisalRequestRepository
        extends JpaRepository<AppraisalRequest, UUID> {

    String ELIGIBLE_LISTINGS = """
            FROM AppraisalRequest r
            JOIN Product p ON p.id = r.listingId
            JOIN Category c ON c.id = p.categoryId
            LEFT JOIN c.parent parentCategory
            WHERE r.sellerId <> :userId AND p.sellerId <> :userId
              AND p.status IN (ACTIVE, HIDDEN, PENDING_APPRAISAL)
              AND (p.storeId IS NULL OR EXISTS (
                SELECT 1 FROM Store s WHERE s.id = p.storeId AND s.status <> BLOCKED
                  AND s.ownerId <> :userId AND NOT EXISTS (
                    SELECT 1 FROM StoreStaff st WHERE st.store.id = s.id AND st.user.id = :userId
                  )
              ))
              AND EXISTS (
                SELECT 1 FROM Appraiser a JOIN AppraiserCategory ac ON ac.appraiserId = a.id
                WHERE a.userId = :userId AND a.status = ACTIVE
                  AND (ac.categoryId = c.id OR ac.categoryId = parentCategory.id)
              )
            """;

    @Query("""
            SELECT r FROM AppraisalRequest r LEFT JOIN Product p ON p.id = r.listingId
            WHERE (p.storeId IS NULL AND r.sellerId = :sellerId) OR p.storeId = :storeId
            """)
    Page<AppraisalRequest> findSellerRequests(
            @Param("sellerId") UUID sellerId, @Param("storeId") UUID storeId, Pageable pageable);
    boolean existsByIdAndSellerId(UUID id, UUID sellerId);

    @Query("SELECT r " + ELIGIBLE_LISTINGS
            + " AND r.status = OPEN AND (r.deadline IS NULL OR r.deadline > :now)"
            + " AND NOT EXISTS ("
            + "SELECT 1 FROM Store s WHERE s.id = p.storeId AND s.appraisalCooldownUntil > :now)")
    Page<AppraisalRequest> findEligibleOpenRequests(
            @Param("userId") UUID userId, @Param("now") Instant now, Pageable pageable);

    @Query("SELECT COUNT(r) > 0 " + ELIGIBLE_LISTINGS + " AND r.id = :requestId")
    boolean canAppraise(@Param("requestId") UUID requestId, @Param("userId") UUID userId);
    
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM AppraisalRequest r WHERE r.id = :id")
    Optional<AppraisalRequest> findByIdForUpdate(@Param("id") UUID id);
}
