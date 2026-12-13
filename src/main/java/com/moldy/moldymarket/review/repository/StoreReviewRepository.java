package com.moldy.moldymarket.review.repository;


import com.moldy.moldymarket.review.entity.StoreReview;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StoreReviewRepository extends JpaRepository<StoreReview, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from StoreReview r where r.id = :id")
    Optional<StoreReview> findByIdForUpdate(@Param("id") UUID id);
    boolean existsByOrderId(UUID orderId);

    Optional<StoreReview> findByOrderId(UUID orderId);

    @Query("""
            select r from StoreReview r
            where r.storeId = :storeId
              and (:rating is null or r.rating = :rating)
              and (:withComment = false or length(trim(r.comment)) > 0)
            order by r.createdAt desc, r.id desc
            """)
    Page<StoreReview> findStoreReviews(UUID storeId, Integer rating, boolean withComment, Pageable page);

    @Query("""
            select r.rating as rating, count(r) as reviewCount,
                   sum(case when length(trim(r.comment)) > 0 then 1 else 0 end) as commentCount
            from StoreReview r where r.storeId = :storeId group by r.rating
            """)
    List<RatingCount> countStoreRatings(UUID storeId);

    interface RatingCount {
        int getRating();
        long getReviewCount();
        long getCommentCount();
    }

    List<StoreReview> findAllBySellerIdOrderByCreatedAtDesc(UUID sellerId);
}
