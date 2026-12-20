package com.moldy.moldymarket.order.entity;

import com.moldy.moldymarket.voucher.model.VoucherIssuer;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.FieldDefaults;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "checkout_vouchers",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_checkout_voucher_type", columnNames = {"checkout_group_id", "issuer"}),
                @UniqueConstraint(name = "uk_checkout_voucher_voucher", columnNames = {"checkout_group_id", "voucher_id"})
        },
        indexes = @Index(name = "idx_checkout_vouchers_checkout", columnList = "checkout_group_id"))
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@FieldDefaults(level = AccessLevel.PRIVATE)
public class CheckoutVoucher {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;

    @Column(name = "checkout_group_id", nullable = false, updatable = false)
    UUID checkoutGroupId;

    @Column(name = "voucher_id", nullable = false, updatable = false)
    UUID voucherId;

    @Column(name = "voucher_code", nullable = false, updatable = false, length = 50)
    String voucherCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    VoucherIssuer issuer;

    @Column(name = "discount_amount", nullable = false, updatable = false, precision = 19, scale = 2)
    BigDecimal discountAmount;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    public CheckoutVoucher(UUID checkoutGroupId, UUID voucherId, String voucherCode,
                           VoucherIssuer issuer, BigDecimal discountAmount) {
        this.checkoutGroupId = checkoutGroupId;
        this.voucherId = voucherId;
        this.voucherCode = voucherCode;
        this.issuer = issuer;
        this.discountAmount = discountAmount;
    }

    @PrePersist
    protected void onCreate() {
        this.createdAt = Instant.now();
    }
}
