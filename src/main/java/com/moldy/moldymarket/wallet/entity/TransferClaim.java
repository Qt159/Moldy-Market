package com.moldy.moldymarket.wallet.entity;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/** Assigned only while holding a write lock on the settlement or withdrawal. */
@Embeddable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TransferClaim {
    @Column(name = "transfer_claimed_by")
    private UUID adminId;
    @Column(name = "transfer_claimed_at")
    private Instant claimedAt;

    private TransferClaim(UUID adminId) {
        this.adminId = adminId;
        this.claimedAt = Instant.now();
    }

    public static TransferClaim acquire(TransferClaim existing, UUID actor) {
        if (actor == null) throw new AppException(ErrorCode.FORBIDDEN);
        if (existing == null) return new TransferClaim(actor);
        if (!existing.belongsTo(actor)) throw new AppException(ErrorCode.DATA_CONFLICT);
        return existing;
    }

    // A payout submitted to a provider must never be picked up as a manual transfer.
    public static TransferClaim automated() {
        return new TransferClaim(null);
    }

    public boolean belongsTo(UUID actor) {
        return actor != null && actor.equals(adminId);
    }

    public static void requireOwner(TransferClaim claim, UUID actor) {
        if (claim == null || !claim.belongsTo(actor)) throw new AppException(ErrorCode.FORBIDDEN);
    }
}
