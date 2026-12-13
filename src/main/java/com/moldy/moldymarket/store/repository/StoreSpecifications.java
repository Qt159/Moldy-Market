package com.moldy.moldymarket.store.repository;

import com.moldy.moldymarket.common.util.LikePatternUtils;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.entity.StoreStatus;
import org.springframework.data.jpa.domain.Specification;

public final class StoreSpecifications {

    private StoreSpecifications() {}

    public static Specification<Store> keyword(String keyword) {
        return (root, q, cb) -> {
            String pattern = LikePatternUtils.toContainsPattern(keyword);
            return pattern == null
                    ? null : cb.like(cb.lower(root.get("name")), pattern, LikePatternUtils.ESCAPE_CHAR);
        };
    }

    public static Specification<Store> hasStatus(StoreStatus status) {
        return (root, q, cb) -> status == null
                ? null : cb.equal(root.get("status"), status);
    }
}
