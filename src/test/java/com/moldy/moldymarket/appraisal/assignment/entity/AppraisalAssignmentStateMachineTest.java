package com.moldy.moldymarket.appraisal.assignment.entity;

import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalAssignmentStatus;
import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalSourceType;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class AppraisalAssignmentStateMachineTest {

    private AppraisalAssignment assigned() {
        return new AppraisalAssignment(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), null, AppraisalSourceType.APPRAISER_APPLICATION, new BigDecimal("50000"));
    }

    @Test void newAssignment_isAssigned() {
        assertThat(assigned().getStatus()).isEqualTo(AppraisalAssignmentStatus.ASSIGNED);
    }

    @Test void start_transitions_toInProgress() {
        var a = assigned();
        a.start();
        assertThat(a.getStatus()).isEqualTo(AppraisalAssignmentStatus.IN_PROGRESS);
        assertThat(a.getStartedAt()).isNotNull();
    }

    @Test void complete_fromInProgress_works() {
        var a = assigned();
        a.start();
        a.complete();
        assertThat(a.getStatus()).isEqualTo(AppraisalAssignmentStatus.COMPLETED);
        assertThat(a.getCompletedAt()).isNotNull();
    }

    @Test void start_fromCompleted_throws() {
        var a = assigned();
        a.start(); a.complete();
        assertThatThrownBy(a::start).isInstanceOf(IllegalStateException.class);
    }

    @Test void cancel_fromInProgress_works() {
        var a = assigned();
        a.start();
        a.cancel();
        assertThat(a.getStatus()).isEqualTo(AppraisalAssignmentStatus.CANCELLED);
    }

    @Test void cancel_fromCompleted_throws() {
        var a = assigned();
        a.start(); a.complete();
        assertThatThrownBy(a::cancel).isInstanceOf(IllegalStateException.class);
    }

    @Test void directClaim_allowsZeroFee() {
        assertThatCode(() -> new AppraisalAssignment(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                null, null, AppraisalSourceType.DIRECT_CLAIM, BigDecimal.ZERO))
            .doesNotThrowAnyException();
    }

    @Test void nonDirectClaim_zeroFee_throws() {
        assertThatThrownBy(() -> new AppraisalAssignment(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), null, AppraisalSourceType.APPRAISER_APPLICATION, BigDecimal.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void rejectionCount_incrementsCorrectly() {
        var a = assigned();
        assertThat(a.getRejectionCount()).isEqualTo(0);
        a.incrementRejectionCount();
        a.incrementRejectionCount();
        assertThat(a.getRejectionCount()).isEqualTo(2);
    }
}
