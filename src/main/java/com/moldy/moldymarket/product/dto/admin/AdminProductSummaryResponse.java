package com.moldy.moldymarket.product.dto.admin;

import com.moldy.moldymarket.product.entity.ProductStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record AdminProductSummaryResponse(
        UUID id,
        String title,
        BigDecimal price,
        ProductStatus status,
        Instant createdAt,
        String thumbnailUrl,
        UserRef seller,
        StoreRef store,
        UserRef lockTarget,
        long sellerActiveProducts,
        List<String> flags,
        String removalReason,
        Instant removedAt
) {
}
