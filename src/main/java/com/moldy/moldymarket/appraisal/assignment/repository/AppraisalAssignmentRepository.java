package com.moldy.moldymarket.appraisal.assignment.repository;

import com.moldy.moldymarket.appraisal.assignment.entity.AppraisalAssignment;
import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalAssignmentStatus;
import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AppraisalAssignmentRepository
        extends JpaRepository<AppraisalAssignment, UUID> {

    Optional<AppraisalAssignment> findByAppraisalRequestId(UUID appraisalRequestId);

    List<AppraisalAssignment> findAllByAppraisalRequestIdIn(Collection<UUID> appraisalRequestIds);

    boolean existsByAppraisalRequestId(UUID appraisalRequestId);
    boolean existsByAppraisalRequestIdAndAppraiserId(UUID appraisalRequestId, UUID appraiserId);

    Page<AppraisalAssignment> findAllByAppraiserId(UUID appraiserId, Pageable pageable);

    @Query("""
            SELECT a FROM AppraisalAssignment a JOIN AppraisalRequest r ON r.id = a.appraisalRequestId
            LEFT JOIN Product p ON p.id = r.listingId
            WHERE (p.storeId IS NULL AND a.sellerId = :sellerId) OR p.storeId = :storeId
            """)
    Page<AppraisalAssignment> findSellerAssignments(
            @Param("sellerId") UUID sellerId, @Param("storeId") UUID storeId, Pageable pageable);

    Page<AppraisalAssignment> findAllByAppraiserIdAndStatus(
            UUID appraiserId, AppraisalAssignmentStatus status, Pageable pageable);

    Page<AppraisalAssignment> findAllBySellerIdAndStatus(
            UUID sellerId,
            AppraisalAssignmentStatus status,
            Pageable pageable);

    Optional<AppraisalAssignment> findByIdAndAppraiserId(UUID id, UUID appraiserId);

    Optional<AppraisalAssignment> findByIdAndSellerId(UUID id, UUID sellerId);

    /**
     * Returns true if the given user (identified by their user ID, which is stored in
     * AppraisalAssignment.appraiserId) has any active assignment for a product whose
     * listing ID is in the supplied set.  Used at checkout to prevent appraisers from
     * purchasing products they appraised.
     *
     * <p>Statuses CANCELLED are excluded so that a historic cancelled assignment does
     * not permanently block purchases.</p>
     */
    @Query("""
            SELECT COUNT(a) > 0
            FROM AppraisalAssignment a
            JOIN AppraisalRequest r ON r.id = a.appraisalRequestId
            WHERE a.appraiserId = :appraiserUserId
              AND r.listingId IN :productIds
              AND a.status <> com.moldy.moldymarket.appraisal.assignment.enums.AppraisalAssignmentStatus.CANCELLED
            """)
    boolean existsActiveAppraisalForProducts(
            @Param("appraiserUserId") UUID appraiserUserId,
            @Param("productIds") Collection<UUID> productIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM AppraisalAssignment a WHERE a.id = :id")
    Optional<AppraisalAssignment> findByIdForUpdate(@Param("id") UUID id);
}
