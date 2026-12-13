package com.moldy.moldymarket.review.service;

import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.store.service.StoreAccessGuard;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.review.dto.CreateStoreReviewRequest;
import com.moldy.moldymarket.review.dto.ReplyStoreReviewRequest;
import com.moldy.moldymarket.review.dto.StoreRatingSummaryResponse;
import com.moldy.moldymarket.review.dto.StoreReviewResponse;
import com.moldy.moldymarket.review.entity.StoreReview;
import com.moldy.moldymarket.review.repository.StoreReviewRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class StoreReviewService {

    StoreReviewRepository reviewRepository;
    OrderRepository orderRepository;
    StoreAccessGuard storeAccessGuard;
    CurrentUser currentUser;

    @Transactional
    public StoreReviewResponse createReview(CreateStoreReviewRequest request) {
        var buyer = currentUser.findCurrentUser();
        Order order = orderRepository.findById(request.orderId())
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));

        if (!order.getBuyerId().equals(buyer.getId())) {
            throw new AppException(ErrorCode.ORDER_NOT_EXISTED);
        }
        if (order.getStatus() != OrderStatus.COMPLETED) {
            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }
        if (reviewRepository.existsByOrderId(order.getId())) {
            throw new AppException(ErrorCode.REVIEW_ALREADY_EXISTS);
        }

        String trimmedComment = request.comment() != null && !request.comment().isBlank()
                ? request.comment().trim()
                : null;
        String buyerName = buyer.getFullName() != null && !buyer.getFullName().isBlank()
                ? buyer.getFullName().trim()
                : "Buyer";

        StoreReview review = StoreReview.builder()
                .orderId(order.getId())
                .storeId(order.getStoreId())
                .sellerId(order.getSellerId())
                .buyerId(buyer.getId())
                .buyerName(buyerName)
                .rating(request.rating())
                .comment(trimmedComment)
                .build();

        try {
            return StoreReviewResponse.from(reviewRepository.saveAndFlush(review));
        } catch (DataIntegrityViolationException ex) {
            throw new AppException(ErrorCode.REVIEW_ALREADY_EXISTS);
        }
    }

    @Transactional(readOnly = true)
    public StoreReviewResponse getReviewByOrderId(UUID orderId) {
        UUID buyerId = currentUser.findCurrentUser().getId();
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));

        if (!order.getBuyerId().equals(buyerId)) {
            throw new AppException(ErrorCode.ORDER_NOT_EXISTED);
        }

        return reviewRepository.findByOrderId(orderId)
                .map(StoreReviewResponse::from)
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public StoreRatingSummaryResponse getStoreReviews(
            UUID storeId, Integer rating, boolean withComment, Pageable pageable) {
        var page = reviewRepository.findStoreReviews(
                storeId, rating, withComment, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize()));
        Map<Integer, Long> countsByRating = new HashMap<>();
        long total = 0;
        long stars = 0;
        long commentCount = 0;
        for (var count : reviewRepository.countStoreRatings(storeId)) {
            countsByRating.put(count.getRating(), count.getReviewCount());
            total += count.getReviewCount();
            stars += count.getRating() * count.getReviewCount();
            commentCount += count.getCommentCount();
        }
        double average = total == 0 ? 0.0 : Math.round(stars * 10.0 / total) / 10.0;
        return new StoreRatingSummaryResponse(storeId, average, total,
                page.map(StoreReviewResponse::from).getContent(), countsByRating, commentCount,
                page.getTotalElements(), page.hasNext());
    }

    @Transactional
    public StoreReviewResponse replyToReview(UUID reviewId, ReplyStoreReviewRequest request) {
        UUID actorId = currentUser.findCurrentUser().getId();
        StoreReview review = reviewRepository.findByIdForUpdate(reviewId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));

        if (review.getStoreId() != null) {
            storeAccessGuard.requireStoreAccess(review.getStoreId(), actorId, PermissionConstants.STORE_WORKSPACE_ACCESS);
        } else if (!review.getSellerId().equals(actorId)) {
            throw new AppException(ErrorCode.STORE_ACCESS_DENIED);
        }

        if (review.getSellerReply() != null) throw new AppException(ErrorCode.DATA_CONFLICT);
        review.setSellerReply(request.reply().trim());
        review.setRepliedAt(Instant.now());
        return StoreReviewResponse.from(reviewRepository.save(review));
    }
}
