package com.moldy.moldymarket.appraisal.invitation.service;

import com.moldy.moldymarket.appraisal.assignment.service.AppraisalAssignmentService;
import com.moldy.moldymarket.appraisal.invitation.dto.request.ProposeFeeDto;
import com.moldy.moldymarket.appraisal.invitation.dto.response.AppraisalInvitationResponse;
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
import static org.mockito.ArgumentMatchers.any;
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

    // -------------------------------------------------------------------------
    // Test 1: appraiser proposes a new fee on a PENDING invitation
    // -------------------------------------------------------------------------
    @Test
    void proposeFee_updatesProposedFeeOnPendingInvitation() {
        BigDecimal newFee = new BigDecimal("120000");
        ProposeFeeDto dto = new ProposeFeeDto(newFee);

        when(invitationRepository.findByIdAndAppraiserId(invitationId, appraiserId))
                .thenReturn(Optional.of(pendingInvitation));
        when(invitationMapper.toResponse(pendingInvitation))
                .thenReturn(minimalResponse(invitationId));

        AppraisalInvitationResponse result = invitationService.proposeFee(invitationId, appraiserId, dto);

        assertThat(pendingInvitation.getProposedFee()).isEqualByComparingTo(newFee);
        assertThat(result).isNotNull();
    }

    // -------------------------------------------------------------------------
    // Test 2: proposeFee on a non-pending invitation is rejected
    // -------------------------------------------------------------------------
    @Test
    void proposeFee_rejectsNonPendingInvitation() {
        // Reject the invitation first so it is no longer PENDING
        pendingInvitation.reject();

        when(invitationRepository.findByIdAndAppraiserId(invitationId, appraiserId))
                .thenReturn(Optional.of(pendingInvitation));

        ProposeFeeDto dto = new ProposeFeeDto(new BigDecimal("120000"));

        // The service wraps the IllegalStateException from entity into AppException(DATA_CONFLICT)
        assertThatThrownBy(() -> invitationService.proposeFee(invitationId, appraiserId, dto))
                .isInstanceOfAny(AppException.class, IllegalStateException.class);
    }

    // -------------------------------------------------------------------------
    // Test 3: seller acceptFee → assignment created, invitation accepted
    // -------------------------------------------------------------------------
    @Test
    void acceptFee_createAssignmentAndAcceptsInvitation() {
        when(invitationRepository.findByIdForUpdate(invitationId))
                .thenReturn(Optional.of(pendingInvitation));
        when(requestService.isSellerSide(openRequest, sellerId)).thenReturn(true);
        when(requestRepository.findById(requestId)).thenReturn(Optional.of(openRequest));

        invitationService.acceptFee(invitationId, sellerId);

        verify(assignmentService, times(1)).createFromInvitation(pendingInvitation, appraiserId);
        assertThat(pendingInvitation.getStatus()).isEqualTo(AppraisalInvitationStatus.ACCEPTED);
    }

    // -------------------------------------------------------------------------
    // Test 4: acceptFee by unauthorized seller → FORBIDDEN
    // -------------------------------------------------------------------------
    @Test
    void acceptFee_rejectsUnauthorizedSeller() {
        UUID otherUser = UUID.randomUUID();

        when(invitationRepository.findByIdForUpdate(invitationId))
                .thenReturn(Optional.of(pendingInvitation));
        when(requestRepository.findById(requestId)).thenReturn(Optional.of(openRequest));
        when(requestService.isSellerSide(openRequest, otherUser)).thenReturn(false);

        assertThatThrownBy(() -> invitationService.acceptFee(invitationId, otherUser))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.FORBIDDEN));
    }

    // -------------------------------------------------------------------------
    // Test 5: seller rejectFee → invitation status = REJECTED
    // -------------------------------------------------------------------------
    @Test
    void rejectFee_closesInvitationAsSeller() {
        when(invitationRepository.findByIdForUpdate(invitationId))
                .thenReturn(Optional.of(pendingInvitation));
        when(requestRepository.findById(requestId)).thenReturn(Optional.of(openRequest));
        when(requestService.isSellerSide(openRequest, sellerId)).thenReturn(true);

        invitationService.rejectFee(invitationId, sellerId);

        assertThat(pendingInvitation.getStatus()).isEqualTo(AppraisalInvitationStatus.REJECTED);
    }

    // -------------------------------------------------------------------------
    // Test 6: rejectFee by unauthorized seller → FORBIDDEN
    // -------------------------------------------------------------------------
    @Test
    void rejectFee_rejectsUnauthorizedSeller() {
        UUID otherUser = UUID.randomUUID();

        when(invitationRepository.findByIdForUpdate(invitationId))
                .thenReturn(Optional.of(pendingInvitation));
        when(requestRepository.findById(requestId)).thenReturn(Optional.of(openRequest));
        when(requestService.isSellerSide(openRequest, otherUser)).thenReturn(false);

        assertThatThrownBy(() -> invitationService.rejectFee(invitationId, otherUser))
                .isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.FORBIDDEN));
    }

    // -------------------------------------------------------------------------
    // Helper
    // -------------------------------------------------------------------------
    private static AppraisalInvitationResponse minimalResponse(UUID id) {
        return new AppraisalInvitationResponse(id, null, null,
                new BigDecimal("120000"), null, null,
                AppraisalInvitationStatus.PENDING, null, null, null);
    }
}
