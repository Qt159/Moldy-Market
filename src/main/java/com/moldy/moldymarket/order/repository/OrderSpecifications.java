package com.moldy.moldymarket.order.repository;

import com.moldy.moldymarket.common.util.LikePatternUtils;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderItem;
import com.moldy.moldymarket.order.enums.OrderStatus;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;

public final class OrderSpecifications {

    private OrderSpecifications() {}

    public static Specification<Order> hasStatus(OrderStatus status) {
        return (root, query, cb) -> status == null ? null : cb.equal(root.get("status"), status);
    }

    public static Specification<Order> adminKeywordContains(String keywordPattern) {
        return (root, query, cb) -> {
            if (keywordPattern == null) return null;
            var matchingItems = query.subquery(Integer.class);
            var item = matchingItems.from(OrderItem.class);
            char escape = LikePatternUtils.ESCAPE_CHAR;
            matchingItems.select(cb.literal(1)).where(
                    cb.equal(item.get("order"), root),
                    cb.like(cb.lower(item.get("productName")), keywordPattern, escape));
            return cb.or(
                    cb.like(cb.lower(root.get("orderCode")), keywordPattern, escape),
                    cb.like(cb.lower(root.get("receiverName")), keywordPattern, escape),
                    cb.like(root.get("receiverPhone"), keywordPattern, escape),
                    cb.exists(matchingItems));
        };
    }

    public static Specification<Order> createdFrom(Instant fromInstant) {
        return (root, query, cb) -> fromInstant == null
                ? null
                : cb.greaterThanOrEqualTo(root.get("createdAt"), fromInstant);
    }

    public static Specification<Order> createdBefore(Instant toInstant) {
        return (root, query, cb) -> toInstant == null
                ? null
                : cb.lessThan(root.get("createdAt"), toInstant);
    }
}
