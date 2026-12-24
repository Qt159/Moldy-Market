package com.moldy.moldymarket.wallet.entity;

import com.moldy.moldymarket.wallet.enums.EvidenceKind;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.FieldDefaults;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
@Entity
@Table(name = "transfer_evidence", uniqueConstraints = @UniqueConstraint(name = "uk_transfer_evidence_ref",
columnNames = {"reference_type", "reference_id"}))
public class TransferEvidence {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    EvidenceKind kind;

    @Column(name = "reference_type", nullable = false, length = 30)
    String referenceType;

    @Column(name = "reference_id", nullable = false, length = 64)
    String referenceId;

    @Column(length = 255)
    String note;

    @Column(name = "submitted_by", nullable = false)
    UUID submittedBy;

    @Column(name = "submitted_at", nullable = false)
    Instant submittedAt = Instant.now();

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "transfer_evidence_files", joinColumns = @JoinColumn(name = "evidence_id"))
    @OrderColumn(name = "media_order")
    @Column(name = "file_id", nullable = false)
    List<UUID> fileIds = new ArrayList<>();
}
