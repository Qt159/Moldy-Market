package com.moldy.moldymarket.commission.entity;

import com.moldy.moldymarket.appraiser.enums.VerificationLevel;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class AppraiserCommissionEntityTest {

    @Test void basicAppraiser_splitIs70_30() {
        var c = new AppraiserCommission(UUID.randomUUID(), UUID.randomUUID(), VerificationLevel.BASIC, new BigDecimal("100000"));
        assertThat(c.getAppraiserEarnings()).isEqualByComparingTo("70000");
        assertThat(c.getPlatformFee()).isEqualByComparingTo("30000");
        assertThat(c.getAppraiserRate()).isEqualByComparingTo("70.00");
    }

    @Test void advancedAppraiser_splitIs75_25() {
        var c = new AppraiserCommission(UUID.randomUUID(), UUID.randomUUID(), VerificationLevel.ADVANCED, new BigDecimal("100000"));
        assertThat(c.getAppraiserEarnings()).isEqualByComparingTo("75000");
        assertThat(c.getPlatformFee()).isEqualByComparingTo("25000");
    }

    @Test void zeroFee_throwsIllegalArgument() {
        assertThatThrownBy(() -> new AppraiserCommission(UUID.randomUUID(), UUID.randomUUID(), VerificationLevel.BASIC, BigDecimal.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void markAsPaid_updatesStatus() {
        var c = new AppraiserCommission(UUID.randomUUID(), UUID.randomUUID(), VerificationLevel.BASIC, new BigDecimal("50000"));
        c.markAsPaid();
        assertThat(c.getStatus()).isEqualTo(com.moldy.moldymarket.commission.enums.CommissionStatus.PAID);
        assertThat(c.getPaidAt()).isNotNull();
    }

    @Test void cancel_onEarned_succeeds() {
        var c = new AppraiserCommission(UUID.randomUUID(), UUID.randomUUID(), VerificationLevel.BASIC, new BigDecimal("50000"));
        c.cancel();
        assertThat(c.getStatus()).isEqualTo(com.moldy.moldymarket.commission.enums.CommissionStatus.CANCELLED);
    }

    @Test void markAsPaid_afterCancel_throws() {
        var c = new AppraiserCommission(UUID.randomUUID(), UUID.randomUUID(), VerificationLevel.BASIC, new BigDecimal("50000"));
        c.cancel();
        assertThatThrownBy(c::markAsPaid).isInstanceOf(IllegalStateException.class);
    }
}
