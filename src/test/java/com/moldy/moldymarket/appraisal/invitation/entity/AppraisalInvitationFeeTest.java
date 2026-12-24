package com.moldy.moldymarket.appraisal.invitation.entity;

import com.moldy.moldymarket.appraisal.invitation.dto.request.CreateInvitationDto;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class AppraisalInvitationFeeTest {

    private AppraisalInvitation pending() {
        return new AppraisalInvitation(
                UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("100000"), "Please review my item",
                Instant.now().plusSeconds(3600));
    }

    @Test void pendingInvitationKeepsTheOfferedFee() {
        var inv = pending();
        assertThat(inv.getProposedFee()).isEqualByComparingTo("100000");
        assertThat(inv.getStatus()).isEqualTo(com.moldy.moldymarket.appraisal.invitation.enums.AppraisalInvitationStatus.PENDING);
    }

    @Test void createInvitationRejectsZeroFee() {
        var dto = new CreateInvitationDto(UUID.randomUUID(), BigDecimal.ZERO,
                "Please review my item", Instant.now().plusSeconds(3600));
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(dto))
                    .extracting(v -> v.getPropertyPath().toString()).containsExactly("proposedFee");
        }
    }

    @Test void acceptedInvitationKeepsTheAgreedFeeAndCannotBeCancelled() {
        var inv = pending();
        inv.accept();
        assertThatThrownBy(inv::cancel).isInstanceOf(IllegalStateException.class);
        assertThat(inv.getProposedFee()).isEqualByComparingTo("100000");
    }

    @Test void accept_transitions_thenCannotModify() {
        var inv = pending();
        inv.accept();
        assertThat(inv.getStatus()).isEqualTo(com.moldy.moldymarket.appraisal.invitation.enums.AppraisalInvitationStatus.ACCEPTED);
        assertThatThrownBy(inv::reject).isInstanceOf(IllegalStateException.class);
    }

    @Test void reject_transitions_thenCannotModify() {
        var inv = pending();
        inv.reject();
        assertThat(inv.getStatus()).isEqualTo(com.moldy.moldymarket.appraisal.invitation.enums.AppraisalInvitationStatus.REJECTED);
        assertThatThrownBy(inv::cancel).isInstanceOf(IllegalStateException.class);
    }
}
