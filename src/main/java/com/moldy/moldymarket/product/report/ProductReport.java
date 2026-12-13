package com.moldy.moldymarket.product.report;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "product_reports")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ProductReport {
    public enum Reason { MISLEADING, PROHIBITED, SPAM, OTHER }
    public enum Status { PENDING, DISMISSED, REMOVED }

    @Id
    private UUID id = UUID.randomUUID();
    @Column(nullable = false)
    private UUID productId;
    @Column(nullable = false)
    private String productTitle;
    @Column(nullable = false)
    private UUID reporterId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Reason reason;
    @Column(length = 500)
    private String detail;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.PENDING;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();
    private Instant resolvedAt;
    @Column(length = 500)
    private String resolution;

    ProductReport(UUID productId, String productTitle, UUID reporterId, Reason reason, String detail) {
        this.productId = productId;
        this.productTitle = productTitle;
        this.reporterId = reporterId;
        this.reason = reason;
        this.detail = detail;
    }

    void resolve(Status status, String resolution) {
        this.status = status;
        this.resolution = resolution;
        this.resolvedAt = Instant.now();
    }
}
