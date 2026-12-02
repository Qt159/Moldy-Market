package com.moldy.moldymarket.order.repository;

import com.moldy.moldymarket.common.util.LikePatternUtils;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.OrderStatus;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;

public final class OrderSpecifications {

    private OrderSpecifications() {}

    public static Specification<Order> hasStatus(OrderStatus status) {
        return (root, query, cb) -> status == null ? null : cb.equal(root.get("status"), status);
    }

    public static Specification<Order> orderCodeContains(String keywordPattern) {
        return (root, query, cb) -> keywordPattern == null
                ? null
                : cb.like(cb.lower(root.get("orderCode")), keywordPattern, LikePatternUtils.ESCAPE_CHAR);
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
