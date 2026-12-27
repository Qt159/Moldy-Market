package com.moldy.moldymarket.dispute.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.dispute.dto.request.DisputeCreationRequest;
import com.moldy.moldymarket.dispute.dto.request.ReviewDisputeRequest;
import com.moldy.moldymarket.dispute.dto.response.DisputeResponse;
import com.moldy.moldymarket.dispute.dto.response.DisputeSummaryResponse;
import com.moldy.moldymarket.dispute.entity.DisputeRequest;
import com.moldy.moldymarket.dispute.enums.DisputeStatus;
import com.moldy.moldymarket.dispute.event.DisputeStatusChangedEvent;
import com.moldy.moldymarket.dispute.mapper.DisputeMapper;
import com.moldy.moldymarket.dispute.repository.DisputeRepository;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.event.OrderStatusChangedEvent;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.service.OrderFundsService;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;


import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@ConditionalOnProperty(name = "features.disputes.enabled", havingValue = "true", matchIfMissing = true)
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class DisputeService {
    DisputeRepository disputeRepository;
    OrderRepository orderRepository;
    CurrentUser currentUser;
    DisputeMapper disputeMapper;
    OrderFundsService orderFundsService;
    OrderFundsRepository fundsRepository;
    ApplicationEventPublisher applicationEventPublisher;
    FileStorageService fileStorageService;

    //buyers
    @Transactional
    public DisputeResponse createDispute(DisputeCreationRequest request) {
        var user = currentUser.findCurrentUser();

        var order = lockOrder(request.orderId());

        //validate order
        if(!order.getBuyerId().equals(user.getId())) throw new AppException(ErrorCode.ORDER_NOT_EXISTED);
        var rejection = DisputeEligibility.rejection(order, Instant.now());
        if (rejection.isPresent()) throw new AppException(rejection.get());
        var existingDispute = disputeRepository.findByOrderId(order.getId());
        if (request.imageFileIds() != null && request.imageUrls() != null && !request.imageUrls().isEmpty())
            throw new AppException(ErrorCode.INVALID_REQUEST, "Use either imageUrls or imageFileIds");
        DisputeRequest disputeRequest;
        if(existingDispute.isPresent()){
            disputeRequest = existingDispute.get();
            if(!disputeRequest.getStatus().equals(DisputeStatus.CANCELLED))
                throw new AppException(ErrorCode.DISPUTE_EXISTED);
            fileStorageService.unlinkFiles(disputeRequest.getImageFileIds());
            List<UUID> mediaIds = request.imageFileIds() == null ? List.of() : request.imageFileIds();
            fileStorageService.validateAndLinkFiles(mediaIds, user.getId(), FilePurpose.DISPUTE_EVIDENCE);
            disputeRequest.reopen(request.reason(), request.description(), request.imageUrls());
            disputeRequest.setImageFileIds(mediaIds);
        } else {
            List<UUID> mediaIds = request.imageFileIds() == null ? List.of() : request.imageFileIds();
            fileStorageService.validateAndLinkFiles(mediaIds, user.getId(), FilePurpose.DISPUTE_EVIDENCE);
            disputeRequest = DisputeRequest.builder()
                    .buyerId(user.getId())
                    .sellerId(order.getSellerId())
                    .orderId(order.getId())
                    .reason(request.reason())
                    .description(request.description())
                    .imageUrls(request.imageUrls())
                    .build();
            disputeRequest.setImageFileIds(mediaIds);
            disputeRepository.save(disputeRequest);
        }
        OrderStatus previous = order.getStatus();
        order.setStatus(OrderStatus.DISPUTED);
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(order.getId(), order.getBuyerId(),
                order.getSellerId(), user.getId(), previous, OrderStatus.DISPUTED, request.reason().name()));

        return withMedia(disputeMapper.toDisputeResponse(disputeRequest), disputeRequest);
    }

    @Transactional(readOnly = true)
    public DisputeResponse getMyDispute(UUID orderId){
        var disputeRequest = disputeRepository.findByOrderId(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.DISPUTE_NOT_EXISTED));
        var user = currentUser.findCurrentUser();
        if (!user.getId().equals(disputeRequest.getBuyerId()) && !user.getId().equals(disputeRequest.getSellerId()))
            throw new AppException(ErrorCode.DISPUTE_NOT_EXISTED);
        return withMedia(disputeMapper.toDisputeResponse(disputeRequest), disputeRequest);
    }

    @Transactional(readOnly = true)
    public List<DisputeSummaryResponse> getAllMyDispute(){
        var user = currentUser.findCurrentUser();
        return mapDisputeSummaries(disputeRepository.findAllDisputeByBuyerId(user.getId()));
    }

    /**
     * Returns all disputes where the authenticated user is the seller on the order.
     * Authorization: only disputes whose {@code sellerId} matches the caller are returned —
     * the query itself enforces the scope so there is no IDOR risk.
     */
    @Transactional(readOnly = true)
    public List<DisputeSummaryResponse> getAllMyDisputeAsSeller() {
        var user = currentUser.findCurrentUser();
        return mapDisputeSummaries(disputeRepository.findAllDisputeBySellerId(user.getId()));
    }

    @Transactional
    public DisputeResponse cancelMyDispute(UUID orderId){
        var order = lockOrder(orderId);
        if (!order.getBuyerId().equals(currentUser.findCurrentUser().getId()))
            throw new AppException(ErrorCode.ORDER_NOT_EXISTED);
        var disputeRequest = disputeRepository.findByOrderId(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.DISPUTE_NOT_EXISTED));
        requireOpenDispute(order, disputeRequest);
        order.setStatus(resolveStatusBeforeDispute(order));
        disputeRequest.cancel();
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(order.getId(), order.getBuyerId(),
                order.getSellerId(), order.getBuyerId(), OrderStatus.DISPUTED, order.getStatus(), "Dispute cancelled"));
        return withMedia(disputeMapper.toDisputeResponse(disputeRequest), disputeRequest);
    }

    //admin
    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('ADMIN')")
    public List<DisputeSummaryResponse> getDisputesForAdmin(){
        return mapDisputeSummaries(disputeRepository.findAll());
    }
    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('ADMIN')")
    public DisputeResponse getDetailDisputeForAdmin(UUID id){
        var disputeRequest = disputeRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.DISPUTE_NOT_EXISTED));

        return withMedia(disputeMapper.toDisputeResponse(disputeRequest), disputeRequest);
    }
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public DisputeResponse giveDecisionForDispute(UUID id, ReviewDisputeRequest request) {
        var user = currentUser.findCurrentUser();
        UUID orderId = disputeRepository.findOrderIdByDisputeId(id)
                .orElseThrow(() -> new AppException(ErrorCode.DISPUTE_NOT_EXISTED));
        var order = lockOrder(orderId);
        var disputeRequest = disputeRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.DISPUTE_NOT_EXISTED));
        requireOpenDispute(order, disputeRequest);

        switch (request.decision()) {
            case APPROVE -> {
                orderFundsService.refundDisputedOrder(orderId);
                disputeRequest.approve(user.getId(), request.note());
            }
            case REJECT -> {
                disputeRequest.reject(user.getId(), request.note());
                order.setStatus(resolveStatusBeforeDispute(order));
            }
        }
        applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(order.getId(), order.getBuyerId(),
                order.getSellerId(), user.getId(), OrderStatus.DISPUTED, order.getStatus(), request.note()));
        applicationEventPublisher.publishEvent(new DisputeStatusChangedEvent(
                disputeRequest.getId(),
                disputeRequest.getOrderId(),
                disputeRequest.getBuyerId(),
                disputeRequest.getSellerId(),
                disputeRequest.getStatus(),
                disputeRequest.getReviewedAt()
        ));
        return withMedia(disputeMapper.toDisputeResponse(disputeRequest), disputeRequest);
    }

    //helpers
    private OrderStatus resolveStatusBeforeDispute(Order order) {
        if (order.getCompletedAt() != null || order.getReturnDeadline() != null) {
            return OrderStatus.COMPLETED;
        }
        if (order.getDeliveredAt() != null) {
            return OrderStatus.DELIVERED;
        }
        if (order.getShippedAt() != null) {
            return OrderStatus.SHIPPING;
        }
        if (order.getConfirmedAt() != null) {
            return OrderStatus.CONFIRMED;
        }
        return OrderStatus.COMPLETED;
    }
    private List<DisputeSummaryResponse> mapDisputeSummaries(List<DisputeRequest> disputes) {
        if (disputes == null || disputes.isEmpty()) {
            return List.of();
        }
        var orderIds = disputes.stream()
                .map(DisputeRequest::getOrderId)
                .distinct()
                .toList();
        Map<UUID, com.moldy.moldymarket.order.entity.Order> ordersById = orderRepository.findAllByIdInWithItems(orderIds)
                .stream()
                .collect(Collectors.toMap(
                        com.moldy.moldymarket.order.entity.Order::getId,
                        Function.identity(),
                        (existing, replacement) -> existing
                ));
        var approved = disputes.stream().filter(d -> d.getStatus() == DisputeStatus.APPROVED)
                .map(DisputeRequest::getOrderId).distinct().toList();
        Map<UUID, java.math.BigDecimal> refunds = approved.isEmpty() ? Map.of()
                : fundsRepository.findAllById(approved).stream()
                .filter(f -> f.getState() == OrderFunds.State.REFUNDED)
                .collect(Collectors.toMap(OrderFunds::getOrderId, OrderFunds::getBuyerPaidAmount));
        return disputes.stream()
                .map(dispute -> disputeMapper.toDisputeSummaryResponse(dispute, ordersById.get(dispute.getOrderId()),
                        refunds.get(dispute.getOrderId())))
                .toList();
    }

    private Order lockOrder(UUID orderId) {
        return orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.ORDER_NOT_EXISTED));
    }

    private void requireOpenDispute(Order order, DisputeRequest dispute) {
        if (dispute.getStatus() != DisputeStatus.OPEN && dispute.getStatus() != DisputeStatus.PENDING_APPROVAL) {
            throw new AppException(ErrorCode.DISPUTE_INVALID_STATE);
        }
        if (order.getStatus() != OrderStatus.DISPUTED) {
            throw new AppException(ErrorCode.INVALID_ORDER_STATE);
        }
    }

    private DisputeResponse withMedia(DisputeResponse response, DisputeRequest request) {
        var media = fileStorageService.getMediaViews(request.getImageFileIds());
        return new DisputeResponse(response.id(), response.orderId(), response.buyerId(), response.sellerId(),
                response.reason(), response.description(), response.imageUrls(), response.status(),
                response.reviewedBy(), response.reviewedAt(), response.decisionNote(), response.createdAt(),
                request.getImageFileIds(), media == null ? List.of() : media);
    }
}
