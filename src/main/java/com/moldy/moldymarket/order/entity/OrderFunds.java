package com.moldy.moldymarket.order.entity;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.wallet.entity.TransferClaim;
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
        BANK_ACCOUNT_INVALID,
        REFUNDED,
        // Historical collection verified, but settlement has not been reconciled.
        // Neither a payable hold nor a pending bank transfer.
        RECONCILIATION_REQUIRED }

    @Id
    @Column(name = "order_id")
    private UUID orderId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal buyerPaidAmount;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal sellerPayoutAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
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

    @Column(name = "invalid_bank_reason", length = 255)
    private String invalidBankReason;

    @Column(name = "fallback_wallet_owner_id")
    private UUID fallbackWalletOwnerId;

    @Column(name = "reconciled_owner_id", insertable = false, updatable = false)
    private UUID reconciledOwnerId;

    @Embedded
    private TransferClaim transferClaim;

    public void claimTransfer(UUID adminId) {
        if (!isPendingBankTransfer()) throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        transferClaim = TransferClaim.acquire(transferClaim, adminId);
    }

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

    public void settleInvalidBankAccount(UUID adminId, UUID ownerId, String reason,
                                         boolean confirmedNotTransferred, Instant now) {
        if (!isPendingBankTransfer() || transferEvidenceFileId != null || settledAt != null) {
            throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
        }
        TransferClaim.requireOwner(transferClaim, adminId);
        if (!confirmedNotTransferred || ownerId == null || reason == null || reason.strip().length() < 5
                || reason.strip().length() > 255 || now == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        invalidBankReason = reason.strip();
        fallbackWalletOwnerId = ownerId;
        settledAt = now;
        state = State.BANK_ACCOUNT_INVALID;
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
