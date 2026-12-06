package com.moldy.moldymarket.review.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record StoreRatingSummaryResponse(
        UUID storeId,
        double averageRating,
        long reviewCount,
        List<StoreReviewResponse> reviews,
        Map<Integer, Long> countsByRating,
        long commentCount,
        long filteredCount,
        boolean hasNext
) {
}
