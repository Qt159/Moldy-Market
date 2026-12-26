package com.moldy.moldymarket.user.dto.request;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class LockUserRequestTest {
    @Test void acceptsOneMinuteThroughOneYearAndPermanentLocks() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (Integer minutes : new Integer[]{null, 1, 1440, 525600}) {
                assertThat(validator.validate(new LockUserRequest("Test lock reason", minutes))).isEmpty();
            }
            for (int minutes : new int[]{0, 525601}) {
                assertThat(validator.validate(new LockUserRequest("Test lock reason", minutes))).hasSize(1);
            }
        }
    }
}
