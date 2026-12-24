package com.moldy.moldymarket.appraisal.invitation.service;

import com.moldy.moldymarket.appraisal.assignment.service.AppraisalAssignmentService;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import com.moldy.moldymarket.appraisal.invitation.entity.AppraisalInvitation;
import com.moldy.moldymarket.appraisal.invitation.enums.AppraisalInvitationStatus;
import com.moldy.moldymarket.appraisal.invitation.mapper.AppraisalInvitationMapper;
import com.moldy.moldymarket.appraisal.invitation.repository.AppraisalInvitationRepository;
import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequest;
import com.moldy.moldymarket.appraisal.request.repository.AppraisalRequestRepository;
import com.moldy.moldymarket.appraisal.request.service.AppraisalRequestService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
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
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AppraisalInvitationFeeNegotiationTest {

    @Mock AppraisalInvitationRepository invitationRepository;
    @Mock AppraisalRequestRepository requestRepository;
    @Mock AppraisalInvitationMapper invitationMapper;
    @Mock AppraisalAssignmentService assignmentService;
    @Mock AppraisalRequestService requestService;
    @Mock ApplicationEventPublisher events;

    @InjectMocks
    AppraisalInvitationService invitationService;

    private UUID invitationId;
    private UUID requestId;
    private UUID appraiserId;
    private UUID sellerId;

    private AppraisalInvitation pendingInvitation;
    private AppraisalRequest openRequest;

    @BeforeEach
    void setUp() {
        invitationId = UUID.randomUUID();
        requestId    = UUID.randomUUID();
        appraiserId  = UUID.randomUUID();
        sellerId     = UUID.randomUUID();

        // Build a PENDING invitation with a future deadline
        pendingInvitation = new AppraisalInvitation(
                requestId, appraiserId,
                new BigDecimal("100000"),
                "Please review my item",
                Instant.now().plusSeconds(3600));
        ReflectionTestUtils.setField(pendingInvitation, "id", invitationId);

        // Build an OPEN request (use mock since protected no-arg constructor)
        openRequest = mock(AppraisalRequest.class);
        lenient().when(openRequest.getId()).thenReturn(requestId);
        lenient().when(openRequest.getSellerId()).thenReturn(sellerId);
        lenient().when(openRequest.isOpen()).thenReturn(true);

        // Default stub for event publishing dependency (requestRepository.findById inside publishChanged)
        lenient().when(requestRepository.findById(requestId)).thenReturn(Optional.of(openRequest));
    }

    @Test
    void appraiserAcceptsAtTheInvitedFee() {
        when(invitationRepository.findByIdAndAppraiserId(invitationId, appraiserId))
                .thenReturn(Optional.of(pendingInvitation));

        invitationService.accept(invitationId, appraiserId);

        verify(assignmentService).createFromInvitation(pendingInvitation, appraiserId);
        assertThat(pendingInvitation.getStatus()).isEqualTo(AppraisalInvitationStatus.ACCEPTED);
        assertThat(pendingInvitation.getProposedFee()).isEqualByComparingTo("100000");
        verify(events).publishEvent(any(Object.class));
    }

    @Test
    void nonPendingInvitationCannotCreateAnotherAssignment() {
        pendingInvitation.accept();
        when(invitationRepository.findByIdAndAppraiserId(invitationId, appraiserId))
                .thenReturn(Optional.of(pendingInvitation));

        assertThatThrownBy(() -> invitationService.accept(invitationId, appraiserId))
                .isInstanceOfSatisfying(AppException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DATA_CONFLICT));
        verifyNoInteractions(assignmentService, events);
    }

    @Test
    void anotherAppraiserCannotAcceptTheFee() {
        UUID other = UUID.randomUUID();
        when(invitationRepository.findByIdAndAppraiserId(invitationId, other)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> invitationService.accept(invitationId, other))
                .isInstanceOf(EntityNotFoundException.class);
        assertThat(pendingInvitation.isPending()).isTrue();
        verifyNoInteractions(assignmentService, events);
    }

    @Test
    void appraiserCanDeclineWithoutCreatingAnAssignment() {
        when(invitationRepository.findByIdAndAppraiserId(invitationId, appraiserId))
                .thenReturn(Optional.of(pendingInvitation));
        invitationService.reject(invitationId, appraiserId);
        assertThat(pendingInvitation.getStatus()).isEqualTo(AppraisalInvitationStatus.REJECTED);
        verifyNoInteractions(assignmentService);
        verify(events).publishEvent(any(Object.class));
    }

    @Test
    void sellerCanWithdrawTheOffer() {
        when(invitationRepository.findById(invitationId)).thenReturn(Optional.of(pendingInvitation));
        when(requestService.isSellerSide(openRequest, sellerId)).thenReturn(true);
        invitationService.cancel(invitationId, sellerId);
        assertThat(pendingInvitation.getStatus()).isEqualTo(AppraisalInvitationStatus.CANCELLED);
        verifyNoInteractions(assignmentService);
        verify(events).publishEvent(any(Object.class));
    }

    @Test
    void anotherSellerCannotWithdrawTheOffer() {
        UUID other = UUID.randomUUID();
        when(invitationRepository.findById(invitationId)).thenReturn(Optional.of(pendingInvitation));
        when(requestService.isSellerSide(openRequest, other)).thenReturn(false);
        assertThatThrownBy(() -> invitationService.cancel(invitationId, other))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(pendingInvitation.isPending()).isTrue();
        verifyNoInteractions(assignmentService, events);
    }
}
