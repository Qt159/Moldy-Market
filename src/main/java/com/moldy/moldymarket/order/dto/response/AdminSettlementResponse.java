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
        UUID evidenceFileId
) {
    public static AdminSettlementResponse from(
            OrderFunds funds,
            String orderCode,
            UUID sellerId,
            Instant returnDeadline
    ) {
        return new AdminSettlementResponse(
                funds.getOrderId(),
                orderCode,
                sellerId,
                funds.getState().name(),
                funds.getBuyerPaidAmount(),
                funds.getSellerPayoutAmount(),
                funds.getSettlementBankName(),
                funds.getSettlementBankAccountNumber(),
                funds.getSettlementBankAccountHolder(),
                returnDeadline,
                funds.getSettlementRequestedAt(),
                funds.getSettledAt(),
                funds.getTransferEvidenceFileId()
        );
    }
}
