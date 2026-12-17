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
    public enum State { HELD,
        CAPTURED,
        PENDING_BANK_TRANSFER,
        BANK_TRANSFER_COMPLETED,
        REFUNDED }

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

    //snapshot seller's bank information at settlement time
    @Column(length = 150)
    private String settlementBankName;

    @Column(length = 100)
    private String settlementBankAccountNumber;

    @Column(length = 150)
    private String settlementBankAccountHolder;
    private Instant settlementRequestedAt;

    private UUID transferEvidenceFileId;

    @PrePersist
    void onCreate(){
        if(recordedAt == null) recordedAt = Instant.now();
    }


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

    public void requestBankTransfer(
            String bankName,
            String accountNumber,
            String accountHolderName,
            Instant requestedAt
    ) {
        if (state != State.HELD) {
            throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        }

        if (isBlank(bankName) || isBlank(accountNumber)
                || isBlank(accountHolderName) || requestedAt == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST,
                    "Seller bank information is incomplete");
        }

        this.settlementBankName = bankName.trim();
        this.settlementBankAccountNumber = accountNumber.trim();
        this.settlementBankAccountHolder = accountHolderName.trim();
        this.settlementRequestedAt = requestedAt;
        this.state = State.PENDING_BANK_TRANSFER;
    }

    public void completeBankTransfer(UUID evidenceId, Instant now) {
        if (state != State.PENDING_BANK_TRANSFER) {
            throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        }
        if (evidenceId == null || now == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        this.transferEvidenceFileId = evidenceId;
        this.state = State.BANK_TRANSFER_COMPLETED;
        this.settledAt = now;
    }


    public boolean isHeld() {
        return state == State.HELD;
    }

    public boolean isPendingBankTransfer() {
        return state == State.PENDING_BANK_TRANSFER;
    }

    private boolean isBlank(String value){
        return value == null || value.isBlank();
    }
}
