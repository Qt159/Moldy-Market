package com.moldy.moldymarket.appraisal.invitation.entity;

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

    @Test void proposeFee_updatesFeeOnPending() {
        var inv = pending();
        inv.proposeFee(new BigDecimal("200000"));
        assertThat(inv.getProposedFee()).isEqualByComparingTo("200000");
        assertThat(inv.getStatus()).isEqualTo(com.moldy.moldymarket.appraisal.invitation.enums.AppraisalInvitationStatus.PENDING);
    }

    @Test void proposeFee_zeroFee_throws() {
        var inv = pending();
        assertThatThrownBy(() -> inv.proposeFee(BigDecimal.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void proposeFee_onAccepted_throws() {
        var inv = pending();
        inv.accept();
        assertThatThrownBy(() -> inv.proposeFee(new BigDecimal("150000")))
            .isInstanceOf(IllegalStateException.class);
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
