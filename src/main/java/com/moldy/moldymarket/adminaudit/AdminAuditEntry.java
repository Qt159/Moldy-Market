package com.moldy.moldymarket.adminaudit;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "admin_audit_entries")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AdminAuditEntry {
    public enum Action {
        PRODUCT_REMOVE, PRODUCT_RESTORE, USER_LOCK, USER_UNLOCK,
        APPRAISER_APPROVE, APPRAISER_REJECT, APPRAISER_SUSPEND, APPRAISER_RESUME,
        ORDER_COD_COLLECT, ORDER_ADMIN_CANCEL, PAYMENT_TX_REFUND,
        PRODUCT_REPORT_REMOVE, PRODUCT_REPORT_DISMISS, WITHDRAWAL_ACCOUNT_VIEW
    }

    @Id
    private UUID id = UUID.randomUUID();
    @Column(nullable = false)
    private UUID actorId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private Action action;
    @Column(nullable = false)
    private UUID targetId;
    @Column(nullable = false, length = 40)
    private String beforeStatus;
    @Column(nullable = false, length = 40)
    private String afterStatus;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    AdminAuditEntry(UUID actorId, Action action, UUID targetId, Enum<?> beforeStatus, Enum<?> afterStatus) {
        this.actorId = actorId;
        this.action = action;
        this.targetId = targetId;
        this.beforeStatus = beforeStatus.name();
        this.afterStatus = afterStatus.name();
    }
}
