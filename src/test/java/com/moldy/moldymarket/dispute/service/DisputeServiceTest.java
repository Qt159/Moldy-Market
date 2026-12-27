package com.moldy.moldymarket.dispute.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.dispute.dto.request.DisputeCreationRequest;
import com.moldy.moldymarket.dispute.dto.request.ReviewDisputeRequest;
import com.moldy.moldymarket.dispute.dto.response.DisputeResponse;
import com.moldy.moldymarket.dispute.entity.DisputeRequest;
import com.moldy.moldymarket.dispute.enums.DisputeDecision;
import com.moldy.moldymarket.dispute.enums.DisputeReason;
import com.moldy.moldymarket.dispute.enums.DisputeStatus;
import com.moldy.moldymarket.dispute.mapper.DisputeMapper;
import com.moldy.moldymarket.dispute.repository.DisputeRepository;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.order.service.OrderFundsService;
import com.moldy.moldymarket.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DisputeServiceTest {

    @Mock DisputeRepository disputeRepository;
    @Mock OrderRepository orderRepository;
    @Mock CurrentUser currentUser;
    @Mock DisputeMapper disputeMapper;
    @Mock OrderFundsService orderFundsService;
    @Mock ApplicationEventPublisher applicationEventPublisher;
    @Mock FileStorageService fileStorageService;
    @InjectMocks DisputeService disputeService;

    UUID buyerId = UUID.randomUUID();
    UUID sellerId = UUID.randomUUID();
    UUID adminId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    UUID disputeId = UUID.randomUUID();
    User buyer;
    User admin;
    Order completedOrder;

    @BeforeEach
    void setUp() {
        buyer = new User();
        buyer.setId(buyerId);
        admin = new User();
        admin.setId(adminId);

        completedOrder = Order.builder()
                .buyerId(buyerId)
                .sellerId(sellerId)
                .orderCode("ORD-DSP01")
                .status(OrderStatus.DELIVERED)
                .totalAmount(BigDecimal.valueOf(100000))
                .build();
        completedOrder.confirmReceived();
        ReflectionTestUtils.setField(completedOrder, "id", orderId);
    }

    @Test
    void buyerCanOpenDisputeWithinReturnDeadline() {
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(completedOrder));
        when(disputeRepository.findByOrderId(orderId)).thenReturn(Optional.empty());
        when(disputeMapper.toDisputeResponse(any(DisputeRequest.class))).thenReturn(mock(DisputeResponse.class));

        var request = new DisputeCreationRequest(orderId, DisputeReason.DAMAGED, "Item arrived cracked", List.of("https://img.test/1.jpg"));
        var response = disputeService.createDispute(request);

        assertThat(response).isNotNull();
        verify(disputeRepository).save(any(DisputeRequest.class));
        assertThat(completedOrder.getStatus()).isEqualTo(OrderStatus.DISPUTED);
    }

    @Test
    void sellerParticipantCanReadEvidenceAndOutsiderCannot() {
        UUID fileId = UUID.randomUUID();
        var dispute = DisputeRequest.builder().buyerId(buyerId).sellerId(sellerId).orderId(orderId)
                .reason(DisputeReason.DAMAGED).description("Damage evidence").build();
        dispute.setImageFileIds(List.of(fileId));
        when(disputeRepository.findByOrderId(orderId)).thenReturn(Optional.of(dispute));
        when(currentUser.findCurrentUser()).thenReturn(userWithId(sellerId));
        when(disputeMapper.toDisputeResponse(dispute)).thenReturn(mock(DisputeResponse.class));

        disputeService.getMyDispute(orderId);
        verify(fileStorageService).getMediaViews(List.of(fileId));

        when(currentUser.findCurrentUser()).thenReturn(userWithId(UUID.randomUUID()));
        assertThatThrownBy(() -> disputeService.getMyDispute(orderId)).isInstanceOf(AppException.class);
        verify(fileStorageService, times(1)).getMediaViews(List.of(fileId));
    }

    private User userWithId(UUID id) {
        User user = new User();
        user.setId(id);
        return user;
    }

    @Test
    void buyerCannotOpenDisputeAfterReturnDeadline() {
        ReflectionTestUtils.setField(completedOrder, "returnDeadline", Instant.now().minus(1, ChronoUnit.DAYS));
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(completedOrder));

        var request = new DisputeCreationRequest(orderId, DisputeReason.DAMAGED, "Too late", List.of());
        assertThatThrownBy(() -> disputeService.createDispute(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.DISPUTE_PERIOD_EXPIRED);
        verify(disputeRepository, never()).save(any());
    }

    @Test
    void adminCanRejectOpenDisputeAndRevertOrderToCompleted() {
        var dispute = DisputeRequest.builder()
                .buyerId(buyerId).sellerId(sellerId).orderId(orderId)
                .reason(DisputeReason.WRONG_ITEM).description("Wrong color").build();
        ReflectionTestUtils.setField(dispute, "id", disputeId);

        when(currentUser.findCurrentUser()).thenReturn(admin);
        when(disputeRepository.findOrderIdByDisputeId(disputeId)).thenReturn(Optional.of(orderId));
        completedOrder.setStatus(OrderStatus.DISPUTED);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(completedOrder));
        when(disputeRepository.findById(disputeId)).thenReturn(Optional.of(dispute));
        when(disputeMapper.toDisputeResponse(dispute)).thenReturn(mock(DisputeResponse.class));

        disputeService.giveDecisionForDispute(disputeId, new ReviewDisputeRequest(DisputeDecision.REJECT, "Matches listing"));

        assertThat(dispute.getStatus()).isEqualTo(DisputeStatus.REJECTED);
        assertThat(dispute.getReviewedBy()).isEqualTo(adminId);
        assertThat(dispute.getDecisionNote()).isEqualTo("Matches listing");
        assertThat(completedOrder.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        verifyNoInteractions(orderFundsService);
    }

    @Test
    void adminCannotReviewAnAlreadyReviewedDisputeAndNothingIsRefundedTwice() {
        var dispute = DisputeRequest.builder()
                .buyerId(buyerId).sellerId(sellerId).orderId(orderId)
                .reason(DisputeReason.WRONG_ITEM).description("Wrong color").build();
        ReflectionTestUtils.setField(dispute, "id", disputeId);
        dispute.reject(adminId, "Matches listing");

        when(currentUser.findCurrentUser()).thenReturn(admin);
        completedOrder.setStatus(OrderStatus.DISPUTED);
        when(disputeRepository.findOrderIdByDisputeId(disputeId)).thenReturn(Optional.of(orderId));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(completedOrder));
        when(disputeRepository.findById(disputeId)).thenReturn(Optional.of(dispute));

        var request = new ReviewDisputeRequest(DisputeDecision.APPROVE, "Changed my mind");
        assertThatThrownBy(() -> disputeService.giveDecisionForDispute(disputeId, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.DISPUTE_INVALID_STATE);
        verifyNoInteractions(orderFundsService);
    }

    @Test
    void adminCanApproveOpenDisputeRefundOrderAndCreditBuyerWallet() {
        var dispute = DisputeRequest.builder()
                .buyerId(buyerId).sellerId(sellerId).orderId(orderId)
                .reason(DisputeReason.WRONG_ITEM).description("Wrong color").build();
        ReflectionTestUtils.setField(dispute, "id", disputeId);

        when(currentUser.findCurrentUser()).thenReturn(admin);
        when(disputeRepository.findOrderIdByDisputeId(disputeId)).thenReturn(Optional.of(orderId));
        when(disputeRepository.findById(disputeId)).thenReturn(Optional.of(dispute));
        completedOrder.setStatus(OrderStatus.DISPUTED);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(completedOrder));
        when(disputeMapper.toDisputeResponse(dispute)).thenReturn(mock(DisputeResponse.class));

        disputeService.giveDecisionForDispute(disputeId, new ReviewDisputeRequest(DisputeDecision.APPROVE, "Approved refund"));

        assertThat(dispute.getStatus()).isEqualTo(DisputeStatus.APPROVED);
        assertThat(dispute.getReviewedBy()).isEqualTo(adminId);
        assertThat(dispute.getDecisionNote()).isEqualTo("Approved refund");
        verify(orderFundsService).refundDisputedOrder(orderId);
    }

    @Test
    void getAllMyDisputeBatchLoadsOrdersAndMapsSummaries() {
        var dispute = DisputeRequest.builder()
                .buyerId(buyerId).sellerId(sellerId).orderId(orderId)
                .reason(DisputeReason.DAMAGED).description("Damaged item").build();
        ReflectionTestUtils.setField(dispute, "id", disputeId);

        var expectedSummary = new com.moldy.moldymarket.dispute.dto.response.DisputeSummaryResponse(
                disputeId, orderId, "ORD-DSP01", "Camera", "https://img.test/cam.jpg",
                BigDecimal.valueOf(100000), null, DisputeReason.DAMAGED, DisputeStatus.OPEN, null, Instant.now());

        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(disputeRepository.findAllDisputeByBuyerId(buyerId)).thenReturn(List.of(dispute));
        when(orderRepository.findAllByIdInWithItems(List.of(orderId))).thenReturn(List.of(completedOrder));
        when(disputeMapper.toDisputeSummaryResponse(dispute, completedOrder, null)).thenReturn(expectedSummary);

        var result = disputeService.getAllMyDispute();

        assertThat(result).containsExactly(expectedSummary);
        verify(orderRepository).findAllByIdInWithItems(List.of(orderId));
    }

    @Test
    void paidShippingOrderCanOpenItemNotReceivedDisputeAndRestoreShippingOnRejectOrCancel() {
        Order shippingOrder = Order.builder()
                .buyerId(buyerId).sellerId(sellerId).orderCode("ORD-DSP02")
                .status(OrderStatus.SHIPPING).totalAmount(BigDecimal.valueOf(250000)).build();
        shippingOrder.setPaidAt(Instant.now().minus(2, ChronoUnit.DAYS));
        shippingOrder.setConfirmedAt(Instant.now().minus(2, ChronoUnit.DAYS));
        shippingOrder.setShippedAt(Instant.now().minus(1, ChronoUnit.DAYS));
        ReflectionTestUtils.setField(shippingOrder, "id", orderId);

        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(shippingOrder));
        when(disputeRepository.findByOrderId(orderId)).thenReturn(Optional.empty());
        when(disputeMapper.toDisputeResponse(any(DisputeRequest.class))).thenReturn(mock(DisputeResponse.class));

        var request = new DisputeCreationRequest(orderId, DisputeReason.ITEM_NOT_RECEIVED, "Never arrived", List.of());
        disputeService.createDispute(request);
        assertThat(shippingOrder.getStatus()).isEqualTo(OrderStatus.DISPUTED);

        var openDispute = DisputeRequest.builder()
                .buyerId(buyerId).sellerId(sellerId).orderId(orderId)
                .reason(DisputeReason.ITEM_NOT_RECEIVED).description("Never arrived").build();
        ReflectionTestUtils.setField(openDispute, "id", disputeId);
        when(disputeRepository.findByOrderId(orderId)).thenReturn(Optional.of(openDispute));

        disputeService.cancelMyDispute(orderId);
        assertThat(openDispute.getStatus()).isEqualTo(DisputeStatus.CANCELLED);
        assertThat(shippingOrder.getStatus()).isEqualTo(OrderStatus.SHIPPING);

        // Reopen and let admin reject -> still restores SHIPPING (not COMPLETED)
        disputeService.createDispute(request);
        assertThat(shippingOrder.getStatus()).isEqualTo(OrderStatus.DISPUTED);
        when(currentUser.findCurrentUser()).thenReturn(admin);
        when(disputeRepository.findOrderIdByDisputeId(disputeId)).thenReturn(Optional.of(orderId));
        when(disputeRepository.findById(disputeId)).thenReturn(Optional.of(openDispute));

        disputeService.giveDecisionForDispute(disputeId, new ReviewDisputeRequest(DisputeDecision.REJECT, "Carrier still in transit"));
        assertThat(openDispute.getStatus()).isEqualTo(DisputeStatus.REJECTED);
        assertThat(shippingOrder.getStatus()).isEqualTo(OrderStatus.SHIPPING);
    }

    @Test
    void unpaidCodOrderInShippingOrDeliveredCannotOpenDispute() {
        Order unpaidCodOrder = Order.builder()
                .buyerId(buyerId).sellerId(sellerId).orderCode("ORD-DSP03")
                .status(OrderStatus.SHIPPING).totalAmount(BigDecimal.valueOf(250000)).build();
        ReflectionTestUtils.setField(unpaidCodOrder, "id", orderId);

        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(unpaidCodOrder));

        var request = new DisputeCreationRequest(orderId, DisputeReason.ITEM_NOT_RECEIVED, "COD not paid", List.of());
        assertThatThrownBy(() -> disputeService.createDispute(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_ORDER_STATE);
        verify(disputeRepository, never()).save(any());
    }
}
