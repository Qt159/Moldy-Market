package com.moldy.moldymarket.order.dto.request;

import jakarta.validation.constraints.Size;

public record AdminCancelOrderRequest(
        @Size(max = 500, message = "Cancel reason must be at most 500 characters")
        String reason
) {
}
