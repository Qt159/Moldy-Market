package com.moldy.moldymarket.appraisal.request.entity;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class AppraisalRequestStateMachineTest {

    private AppraisalRequest open() {
        return new AppraisalRequest(UUID.randomUUID(), UUID.randomUUID(), "desc", BigDecimal.TEN, null);
    }

    @Test void newRequest_isOpen() {
        assertThat(open().isOpen()).isTrue();
        assertThat(open().getStatus()).isEqualTo(AppraisalRequestStatus.OPEN);
    }

    @Test void assign_then_start_then_complete() {
        var r = open();
        r.assign();
        assertThat(r.getStatus()).isEqualTo(AppraisalRequestStatus.ASSIGNED);
        r.start();
        assertThat(r.getStatus()).isEqualTo(AppraisalRequestStatus.IN_PROGRESS);
        r.complete();
        assertThat(r.getStatus()).isEqualTo(AppraisalRequestStatus.COMPLETED);
    }

    @Test void cancel_fromOpen_works() {
        var r = open();
        r.cancel();
        assertThat(r.getStatus()).isEqualTo(AppraisalRequestStatus.CANCELLED);
    }

    @Test void cancel_fromCompleted_throws() {
        var r = open();
        r.assign(); r.start(); r.complete();
        assertThatThrownBy(r::cancel).isInstanceOf(IllegalStateException.class);
    }

    @Test void complete_fromOpen_throws() {
        assertThatThrownBy(open()::complete).isInstanceOf(IllegalStateException.class);
    }
}
