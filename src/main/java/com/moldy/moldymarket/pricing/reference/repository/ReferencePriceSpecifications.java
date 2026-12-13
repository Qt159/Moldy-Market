package com.moldy.moldymarket.pricing.reference.repository;

import com.moldy.moldymarket.common.util.LikePatternUtils;
import com.moldy.moldymarket.pricing.entity.ReferencePriceEntity;
import org.springframework.data.jpa.domain.Specification;

import java.util.UUID;

public final class ReferencePriceSpecifications {

    private ReferencePriceSpecifications() {}

    public static Specification<ReferencePriceEntity> keyword(String keyword) {
        return (root, q, cb) -> {
            String pattern = LikePatternUtils.toContainsPattern(keyword);
            if (pattern == null) {
                return null;
            }
            return cb.or(
                    cb.like(cb.lower(root.get("brand")), pattern, LikePatternUtils.ESCAPE_CHAR),
                    cb.like(cb.lower(root.get("modelName")), pattern, LikePatternUtils.ESCAPE_CHAR)
            );
        };
    }

    public static Specification<ReferencePriceEntity> hasCategoryId(UUID categoryId) {
        return (root, q, cb) -> categoryId == null
                ? null : cb.equal(root.get("categoryId"), categoryId);
    }
}
