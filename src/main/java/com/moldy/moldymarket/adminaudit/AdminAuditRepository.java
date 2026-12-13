package com.moldy.moldymarket.adminaudit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface AdminAuditRepository extends JpaRepository<AdminAuditEntry, UUID> {
    Page<AdminAuditEntry> findByAction(AdminAuditEntry.Action action, Pageable pageable);
}
