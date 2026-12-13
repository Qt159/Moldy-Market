package com.moldy.moldymarket.order.dto.response;

import com.moldy.moldymarket.order.enums.OrderStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record AdminOrderSummaryResponse(
        UUID id,
        String orderCode,
        OrderStatus status,
        BigDecimal totalAmount,
        Instant createdAt
) {}
