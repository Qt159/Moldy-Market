package com.moldy.moldymarket.order.entity;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "order_funds")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderFunds {
    public enum State { HELD, CAPTURED, REFUNDED }

    @Id
    @Column(name = "order_id")
    private UUID orderId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal buyerPaidAmount;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal sellerPayoutAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private State state;

    @Column(nullable = false)
    private Instant recordedAt;

    private Instant settledAt;

    public OrderFunds(UUID orderId, BigDecimal paidAmount, Instant recordedAt) {
        if (paidAmount == null || paidAmount.signum() < 0) {
            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }
        this.orderId = orderId;
        this.buyerPaidAmount = paidAmount;
        this.sellerPayoutAmount = paidAmount;
        this.state = State.HELD;
        this.recordedAt = recordedAt;
    }

    public void capture(Instant now) {
        settle(State.CAPTURED, now);
    }

    public void refund(Instant now) {
        settle(State.REFUNDED, now);
    }

    private void settle(State outcome, Instant now) {
        if (state != State.HELD) throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        state = outcome;
        settledAt = now;
    }
}
