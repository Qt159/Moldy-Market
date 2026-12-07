package com.moldy.moldymarket.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class LikePatternUtilsTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t\n"})
    @DisplayName("should return null when input is null or blank")
    void should_returnNull_when_inputIsNullOrBlank(String raw) {
        assertThat(LikePatternUtils.toContainsPattern(raw)).isNull();
    }

    @Test
    @DisplayName("should trim, lowercase with Locale.ROOT, and wrap with wildcards")
    void should_trimLowercaseAndWrap_when_normalText() {
        assertThat(LikePatternUtils.toContainsPattern("  ThinkPad T14  "))
                .isEqualTo("%thinkpad t14%");
    }

    @Test
    @DisplayName("should escape backslash, percent, and underscore characters")
    void should_escapeWildcardsAndBackslash_when_specialCharsPresent() {
        assertThat(LikePatternUtils.toContainsPattern("  100%_off\\deal  "))
                .isEqualTo("%100\\%\\_off\\\\deal%");
    }

    @Test
    @DisplayName("should escape standalone wildcard characters without double-escaping")
    void should_escapeStandaloneWildcards() {
        assertThat(LikePatternUtils.toContainsPattern("%")).isEqualTo("%\\%%");
        assertThat(LikePatternUtils.toContainsPattern("_")).isEqualTo("%\\_%");
        assertThat(LikePatternUtils.toContainsPattern("\\")).isEqualTo("%\\\\%");
    }
}
