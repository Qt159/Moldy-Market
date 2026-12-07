package com.moldy.moldymarket.product.report;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

interface ProductReportRepository extends JpaRepository<ProductReport, UUID> {
    boolean existsByProductIdAndReporterIdAndStatus(UUID productId, UUID reporterId, ProductReport.Status status);

    Page<ProductReport> findByReporterId(UUID reporterId, Pageable pageable);

    Page<ProductReport> findByStatus(ProductReport.Status status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select report from ProductReport report where report.id = :id")
    Optional<ProductReport> findForUpdate(@Param("id") UUID id);
}
