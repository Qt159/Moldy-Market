package com.moldy.moldymarket.order.dto.response;


import com.moldy.moldymarket.order.entity.OrderFunds;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record AdminSettlementResponse(
        UUID orderId,
        String orderCode,
        UUID sellerId,
        String state,
        BigDecimal buyerPaidAmount,
        BigDecimal sellerPayoutAmount,
        String bankName,
        String bankAccountNumber,
        String accountHolderName,
        Instant returnDeadline,
        Instant settlementRequestedAt,
        Instant settledAt,
        UUID evidenceFileId,
        boolean claimed,
        boolean claimedByMe
) {
    public static AdminSettlementResponse from(
            OrderFunds funds,
            String orderCode,
            UUID sellerId,
            Instant returnDeadline
    ) {
        return from(funds, orderCode, sellerId, returnDeadline, null);
    }

    public static AdminSettlementResponse from(OrderFunds funds, String orderCode, UUID sellerId,
                                               Instant returnDeadline, UUID viewerId) {
        var claim = funds.getTransferClaim();
        boolean mine = funds.isPendingBankTransfer() && claim != null && claim.belongsTo(viewerId);
        String account = funds.getSettlementBankAccountNumber();
        if (!mine && account != null) account = "****" + (account.length() > 4 ? account.substring(account.length() - 4) : "");
        return new AdminSettlementResponse(
                funds.getOrderId(),
                orderCode,
                sellerId,
                funds.getState().name(),
                funds.getBuyerPaidAmount(),
                funds.getSellerPayoutAmount(),
                funds.getSettlementBankName(),
                account,
                funds.getSettlementBankAccountHolder(),
                returnDeadline,
                funds.getSettlementRequestedAt(),
                funds.getSettledAt(),
                funds.getTransferEvidenceFileId(),
                claim != null, mine
        );
    }

    @Override public String toString() {
        return "AdminSettlementResponse[orderId=" + orderId + "]";
    }
}
