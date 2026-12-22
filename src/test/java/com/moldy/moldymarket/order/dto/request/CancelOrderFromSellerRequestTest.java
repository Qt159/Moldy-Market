package com.moldy.moldymarket.order.dto.request;

import com.moldy.moldymarket.order.enums.CancelReasonCode;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CancelOrderFromSellerRequestTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    @Test
    void shouldAcceptValidCancellationReason() {
        var request = new CancelOrderFromSellerRequest(
                CancelReasonCode.PRODUCT_DAMAGED,
                "The product was damaged during packaging."
        );

        var violations = validator.validate(request);

        assertThat(violations).isEmpty();
    }

    @Test
    void shouldAcceptPredefinedReasonWithoutExplanation() {
        var request = new CancelOrderFromSellerRequest(
                CancelReasonCode.OUT_OF_STOCK,
                null
        );

        var violations = validator.validate(request);

        assertThat(violations).isEmpty();
    }

    @Test
    void shouldRejectMissingReasonCode() {
        var request = new CancelOrderFromSellerRequest(
                null,
                "The product is unavailable."
        );

        var violations = validator.validate(request);

        assertThat(violations)
                .extracting(v -> v.getPropertyPath().toString())
                .contains("reasonCode");
    }

    @Test
    void shouldRejectOtherWithoutExplanation() {
        var request = new CancelOrderFromSellerRequest(
                CancelReasonCode.OTHER,
                null
        );

        var violations = validator.validate(request);

        assertThat(violations)
                .extracting(v -> v.getPropertyPath().toString())
                .contains("reasonValid");
    }

    @Test
    void shouldRejectOtherWithBlankExplanation() {
        var request = new CancelOrderFromSellerRequest(
                CancelReasonCode.OTHER,
                "           "
        );

        var violations = validator.validate(request);

        assertThat(violations).isNotEmpty();
    }

    @Test
    void shouldRejectOtherWithShortExplanation() {
        var request = new CancelOrderFromSellerRequest(
                CancelReasonCode.OTHER,
                "Sorry"
        );

        var violations = validator.validate(request);

        assertThat(violations).isNotEmpty();
    }

    @Test
    void shouldAcceptOtherWithValidExplanation() {
        var request = new CancelOrderFromSellerRequest(
                CancelReasonCode.OTHER,
                "The product requires additional inspection."
        );

        var violations = validator.validate(request);

        assertThat(violations).isEmpty();
    }

    @Test
    void shouldRejectExplanationLongerThan500Characters() {
        var request = new CancelOrderFromSellerRequest(
                CancelReasonCode.PRODUCT_DAMAGED,
                "A".repeat(501)
        );

        var violations = validator.validate(request);

        assertThat(violations)
                .extracting(v -> v.getPropertyPath().toString())
                .contains("reason");
    }

    @Test
    void shouldAcceptExactly500Characters() {
        var request = new CancelOrderFromSellerRequest(
                CancelReasonCode.OTHER,
                "A".repeat(500)
        );

        var violations = validator.validate(request);

        assertThat(violations).isEmpty();
    }

    @Test
    void shouldTrimExplanation() {
        var request = new CancelOrderFromSellerRequest(
                CancelReasonCode.PRODUCT_DAMAGED,
                "   Product was damaged.   "
        );

        assertThat(request.reason())
                .isEqualTo("Product was damaged.");
    }
}