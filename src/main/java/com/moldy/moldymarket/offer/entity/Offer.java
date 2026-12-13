
package com.moldy.moldymarket.offer.entity;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.offer.enums.OfferSide;
import com.moldy.moldymarket.offer.enums.OfferStatus;
import com.moldy.moldymarket.order.enums.OrderStatus;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.FieldDefaults;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@FieldDefaults(level = AccessLevel.PRIVATE)
public class Offer {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;

    @Column(nullable = false, updatable = false)
    UUID productId;

    @Column(nullable = false, updatable = false)
    UUID buyerId;

    @Column(nullable = false, updatable = false)
    UUID sellerId;

    @Column(updatable = false)
    UUID storeId;

    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    BigDecimal originalPrice;

    @Column(nullable = false, precision = 19, scale = 2)
    BigDecimal price;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    OfferSide side;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    OfferStatus status;

    @Column(nullable = false, updatable = false)
    UUID negotiationId;

    @Column(updatable = false)
    UUID previousOfferId;

    @Column(nullable = false, updatable = false)
    Instant createdAt;

    @Column(nullable = false)
    Instant updatedAt;

    // Deadline for responding to this offer
    @Column(nullable = false)
    Instant expiresAt;

    // Deadline for the buyer to purchase after acceptance
    Instant acceptedExpiresAt;

    UUID checkoutGroupId;

    String closeReason;

    @Column(name = "note", length = 300)
    String note;

    @Column(name = "round_number", nullable = false, columnDefinition = "integer not null default 1")
    int roundNumber = 1;

    @Version
    Long version;

    @Builder
    private Offer(
            UUID productId,
            UUID buyerId,
            UUID sellerId,
            UUID storeId,
            BigDecimal originalPrice,
            BigDecimal price,
            OfferSide side,
            UUID negotiationId,
            UUID previousOfferId,
            Instant expiresAt,
            String note,
            Integer roundNumber
    ) {
        this.productId = productId;
        this.buyerId = buyerId;
        this.sellerId = sellerId;
        this.storeId = storeId;
        this.originalPrice = originalPrice;
        this.price = price;
        this.side = side;
        this.negotiationId = negotiationId;
        this.previousOfferId = previousOfferId;
        this.status = OfferStatus.PENDING;
        this.expiresAt = expiresAt;
        this.note = (note != null && !note.isBlank()) ? note.trim() : null;
        this.roundNumber = (roundNumber != null && roundNumber > 0) ? roundNumber : 1;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public void accept(OfferSide actor, Instant now, Instant acceptedDeadline) {
        requirePending(now);
        validateResponder(actor);

        this.status = OfferStatus.ACCEPTED;
        this.acceptedExpiresAt = acceptedDeadline;
    }

    public void reject(OfferSide actor, Instant now) {
        requirePending(now);
        validateResponder(actor);

        this.status = OfferStatus.REJECTED;
    }

    public void cancel(Instant now) {
        requirePending(now);

        this.status = OfferStatus.CANCELLED;
    }

    public void supersede(OfferSide actor, Instant now) {
        requirePending(now);
        validateResponder(actor);

        this.status = OfferStatus.SUPERSEDED;
    }
    public void expire(Instant now) {
        if (this.status != OfferStatus.PENDING) {
            return;
        }

        if (now.isBefore(this.expiresAt)) {
            return;
        }

        this.status = OfferStatus.EXPIRED;
    }

    // Gắn checkoutGroupId khi Buyer tạo đơn theo giá offer đã chốt
    public void linkCheckoutGroup(UUID checkoutGroupId, Instant now) {
        if (this.status != OfferStatus.ACCEPTED) {
            throw new AppException(ErrorCode.OFFER_INVALID_STATE);
        }
        if (this.acceptedExpiresAt == null || !now.isBefore(this.acceptedExpiresAt)) {
            throw new AppException(ErrorCode.OFFER_EXPIRED);
        }
        if (this.checkoutGroupId != null) {
            throw new AppException(ErrorCode.OFFER_INVALID_STATE);
        }
        this.checkoutGroupId = checkoutGroupId;
    }

    public void unlinkCheckoutGroup(UUID checkoutId, Instant now) {
        if (status != OfferStatus.ACCEPTED || !checkoutId.equals(checkoutGroupId)) return;
        checkoutGroupId = null;
        expireAccepted(now);
    }

    // Hết hạn offer ACCEPTED nếu Buyer không checkout trước acceptedExpiresAt
    public void expireAccepted(Instant now) {
        if (this.status != OfferStatus.ACCEPTED || this.checkoutGroupId != null) {
            return;
        }
        if (this.acceptedExpiresAt == null || now.isBefore(this.acceptedExpiresAt)) {
            return;
        }
        this.status = OfferStatus.EXPIRED;
        this.closeReason = "ACCEPTED_CHECKOUT_EXPIRED";
    }

    private void requirePending(Instant now) {
        if (this.status != OfferStatus.PENDING) {
            throw new AppException(ErrorCode.OFFER_INVALID_STATE);
        }

        if (!now.isBefore(this.expiresAt)) {
            throw new AppException(ErrorCode.OFFER_EXPIRED);
        }
    }

    private void validateResponder(OfferSide actor) {
        if (actor == this.side) {
            throw new AppException(ErrorCode.OFFER_NOT_YOUR_TURN);
        }
    }
}
