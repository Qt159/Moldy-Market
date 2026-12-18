package com.moldy.moldymarket.order.event;

import java.math.BigDecimal;
import java.util.UUID;

public record SellerSettlementCompletedEvent(
        UUID orderId,
        UUID sellerId,
        String orderCode,
        BigDecimal amount
) {
}
