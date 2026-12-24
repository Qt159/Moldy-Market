package com.moldy.moldymarket.payment.entity;

import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.enums.TransferType;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.FieldDefaults;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Setter
@Getter
@Builder
@Entity
@NoArgsConstructor
@Table(name = "payment_transactions", uniqueConstraints = @UniqueConstraint(name = "uq_provider_ref", columnNames = {"provider", "external_id"}))
@FieldDefaults(level = AccessLevel.PRIVATE)
@AllArgsConstructor
public class PaymentTransaction {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Setter(AccessLevel.NONE)
    UUID id;

    @Column(name = "provider", nullable = false, updatable = false)
    String provider;


    @Column(name = "external_id", nullable = false, updatable = false, length = 64)
    String externalId;


    @Column(name = "gateway", nullable = false, updatable = false)
    String gateway;

    @Column(name = "transaction_date", nullable = false, updatable = false)
    Instant transactionDate;

    @Column(name = "account_number", nullable = false, updatable = false)
    String accountNumber;

    String subAccount;
    String paymentCode;

    @Column(name = "content", nullable = false, updatable = false)
    String content;

    @Enumerated(EnumType.STRING)
    @Column(name = "transfer_type", nullable = false, updatable = false)
    TransferType transferType;

    String description;

    @Column(name = "transfer_amount", nullable = false, updatable = false)
    BigDecimal transferAmount;

    @Column(name = "reference_code", updatable = false)
    String referenceCode;


    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "match_status", nullable = false)
    MatchStatus matchStatus = MatchStatus.UNMATCHED;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "raw_payload", columnDefinition = "jsonb", updatable = false)
    String rawPayload;

    @Column(name = "received_at", nullable = false, updatable = false)
    Instant receivedAt;

    @Column(name = "reconciliation_required", nullable = false)
    boolean reconciliationRequired;

    @Column(name = "reconciliation_reason", length = 500)
    String reconciliationReason;

    @Column(name = "resolved_payment_id")
    UUID resolvedPaymentId;

    @Column(name = "reconciled_at")
    Instant reconciledAt;

    @Column(name = "processed", nullable = false)
    boolean processed;

    public void markRefunded(Instant now) {
        this.matchStatus = MatchStatus.REFUNDED;
        this.reconciliationRequired = false;
        this.reconciledAt = now;
        this.processed = true;
    }

    public void recordOutcome(String referenceCode, MatchStatus status, boolean reconciliationRequired,
                              String reconciliationReason, UUID resolvedPaymentId) {
        this.referenceCode = referenceCode;
        this.matchStatus = status;
        this.reconciliationRequired = reconciliationRequired;
        this.reconciliationReason = reconciliationReason;
        this.resolvedPaymentId = resolvedPaymentId;
        this.processed = status == MatchStatus.MATCHED || status == MatchStatus.DUPLICATE
                || status == MatchStatus.IGNORED || status == MatchStatus.LATE
                || status == MatchStatus.UNMATCHED || status == MatchStatus.INVALID_REFERENCE
                || status == MatchStatus.ACCOUNT_MISMATCH || status == MatchStatus.AMOUNT_MISMATCH;
    }

    @PrePersist
    void onCreate(){
        this.receivedAt = Instant.now();
    }
}
