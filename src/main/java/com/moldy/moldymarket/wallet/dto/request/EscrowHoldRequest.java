package com.moldy.moldymarket.wallet.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

public record EscrowHoldRequest(
        @NotBlank @Size(max = 80) String orderId, @NotNull UUID buyerId, @NotNull UUID sellerId,
        @NotNull @Positive BigDecimal amount, @NotNull @PositiveOrZero BigDecimal fee) {
}
