package com.moldy.moldymarket.payment.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentMatchingLogicTest {

    @Test
    void accountMatcherHandlesSpacesAndSubAccountsSafely() {
        assertThat(AccountMatcher.matches("0123456789", List.of(), " 0123-456 789 ", null)).isTrue();
        assertThat(AccountMatcher.matches("0123456789", List.of("VA-8888"), "0123456789", "va 8888")).isTrue();
        assertThat(AccountMatcher.matches("0123456789", List.of("VA8888"), "0123456789", "VA9999")).isFalse();
        assertThat(AccountMatcher.matches("VA8888", List.of(), "0123456789", "va-8888")).isTrue();
        assertThat(AccountMatcher.matches("0123456789", List.of(), "9999999999", null)).isFalse();
        assertThat(AccountMatcher.matches("", List.of(), "0123456789", null)).isFalse();
    }

    @Test
    void referenceParserExtractsValidReferenceCaseInsensitivelyWithoutGuessing() {
        var exact = PaymentReferenceParser.parse("mm12ab34cd", "noi dung", null);
        assertThat(exact.hasValidReference()).isTrue();
        assertThat(exact.reference()).isEqualTo("MM12AB34CD");

        var noisyContent = PaymentReferenceParser.parse(null, "MBVCB.123.MM-99AA-11BB.CT tu VCB", null);
        assertThat(noisyContent.hasValidReference()).isTrue();
        assertThat(noisyContent.reference()).isEqualTo("MM99AA11BB");

        var missing = PaymentReferenceParser.parse(null, "chuyen tien mua hang", null);
        assertThat(missing.status()).isEqualTo(PaymentReferenceParser.Status.MISSING);
        assertThat(missing.reference()).isNull();

        var invalid = PaymentReferenceParser.parse("SEVQR999", "chuyen tien MM123", null);
        assertThat(invalid.status()).isEqualTo(PaymentReferenceParser.Status.INVALID);
        assertThat(invalid.hasValidReference()).isFalse();
    }
}
