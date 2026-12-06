package com.moldy.moldymarket.store.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.FieldDefaults;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "stores")
@Getter
@FieldDefaults(level = AccessLevel.PRIVATE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Store {
    @Id
    @GeneratedValue
    UUID id;

    @Column(name = "owner_id", nullable = false)
    UUID ownerId;

    @Column(nullable = false, unique = true)
    String name;

    String description;

    @Column(name = "pickup_address")
    String pickupAddress;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    StoreStatus status = StoreStatus.ACTIVE;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt = Instant.now();

    @Column(name = "appraisal_rejections", nullable = false, columnDefinition = "integer default 0")
    int appraisalRejections;

    @Column(name = "appraisal_cooldown_until")
    Instant appraisalCooldownUntil;

    public boolean isAppraisalCoolingDown(Instant now) {
        return appraisalCooldownUntil != null && now.isBefore(appraisalCooldownUntil);
    }

    public void recordAppraisalRejection(Instant now) {
        if (isAppraisalCoolingDown(now)) return;
        if (++appraisalRejections == 3) {
            appraisalRejections = 0;
            appraisalCooldownUntil = now.plusSeconds(24 * 60 * 60);
        }
    }

    public Store(UUID ownerId, String name, String description, String pickupAddress) {
        this.ownerId = ownerId;
        this.name = name;
        this.description = description;
        this.pickupAddress = pickupAddress;
    }

    // owner cập nhật thông tin shop (không cho sửa ownerId hay createdAt)
    public void update(String name, String description, String pickupAddress) {
        this.name = name;
        this.description = description;
        this.pickupAddress = pickupAddress;
    }

    // Admin khóa/mở khóa shop
    public void changeStatus(StoreStatus status) {
        this.status = status;
    }
}
