package com.moldy.moldymarket.appraisal.report.repository;

import com.moldy.moldymarket.appraisal.report.entity.AppraisalReport;
import com.moldy.moldymarket.appraisal.report.enums.AppraisalReportStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AppraisalReportRepository
        extends JpaRepository<AppraisalReport, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM AppraisalReport r WHERE r.id = :id")
    Optional<AppraisalReport> findByIdForUpdate(@Param("id") UUID id);

    List<AppraisalReport> findAllByAssignmentIdOrderByRevisionNumberDesc(
            UUID assignmentId);

    List<AppraisalReport> findAllByAssignmentIdInOrderByRevisionNumberDesc(
            Collection<UUID> assignmentIds);

    Optional<AppraisalReport> findByIdAndAssignmentId(
            UUID reportId, UUID assignmentId);

    Optional<AppraisalReport> findFirstByAssignmentIdOrderByRevisionNumberDesc(
            UUID assignmentId);

    boolean existsByAssignmentIdAndStatus(
            UUID assignmentId,
            AppraisalReportStatus status);

    boolean existsByAssignmentIdAndRevisionNumber(
            UUID assignmentId,
            Integer revisionNumber);
}
