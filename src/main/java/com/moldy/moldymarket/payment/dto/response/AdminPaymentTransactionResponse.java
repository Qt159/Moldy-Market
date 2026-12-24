package com.moldy.moldymarket.payment.dto.response;

import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.enums.TransferType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record AdminPaymentTransactionResponse(
        UUID id,
        String provider,
        String externalId,
        String gateway,
        String accountNumber,
        String paymentCode,
        String content,
        TransferType transferType,
        BigDecimal transferAmount,
        String referenceCode,
        MatchStatus matchStatus,
        Instant transactionDate,
        Instant receivedAt,
        UUID checkoutGroupId,
        UUID payerId
) {
}
