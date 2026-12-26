package com.moldy.moldymarket.order.dto.request;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record InvalidSettlementAccountRequest(
        @NotBlank @Size(min = 5, max = 255) String reason,
        @AssertTrue boolean confirmedNotTransferred
) {
    public InvalidSettlementAccountRequest {
        if (reason != null) reason = reason.strip();
    }
}
