package com.moldy.moldymarket.payment.dto.request;

import jakarta.validation.constraints.Size;

import java.util.UUID;

public record RefundPaymentTransactionRequest(
        UUID buyerId,
        @Size(max = 500, message = "Note must be at most 500 characters")
        String note
) {
}
