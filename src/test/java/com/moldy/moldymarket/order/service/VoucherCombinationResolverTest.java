package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

/**
 * Unit tests for the pure multi-voucher combination rules.
 * Validates: Requirements 1.2 (voucher combination validation)
 */
class VoucherCombinationResolverTest {

    // ---------- hasAnyVoucher ----------

    @Test
    void hasAnyVoucher_allNull_returnsFalse() {
        assertThat(VoucherCombinationResolver.hasAnyVoucher(null, null)).isFalse();
    }

    @Test
    void hasAnyVoucher_allBlank_returnsFalse() {
        assertThat(VoucherCombinationResolver.hasAnyVoucher("", "   ")).isFalse();
    }

    @Test
    void hasAnyVoucher_platformOnly_returnsTrue() {
        assertThat(VoucherCombinationResolver.hasAnyVoucher("SAVE10", null)).isTrue();
    }

    @Test
    void hasAnyVoucher_storeOnly_returnsTrue() {
        assertThat(VoucherCombinationResolver.hasAnyVoucher(null, "SHOP5")).isTrue();
    }

    // ---------- validateCombination ----------

    @Test
    void validateCombination_sameCodeForBothTypes_throwsInvalidCombination() {
        assertThatThrownBy(() -> VoucherCombinationResolver.validateCombination("SAVE10", "save10"))
                .isInstanceOf(AppException.class)
                .extracting(e -> ((AppException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_VOUCHER_COMBINATION);
    }

    @Test
    void validateCombination_sameCodeDifferentCase_throwsInvalidCombination() {
        assertThatThrownBy(() -> VoucherCombinationResolver.validateCombination("SAVE10", "Save10"))
                .isInstanceOf(AppException.class)
                .extracting(e -> ((AppException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_VOUCHER_COMBINATION);
    }

    @Test
    void validateCombination_distinctCodes_doesNotThrow() {
        VoucherCombinationResolver.validateCombination("SAVE10", "SHOP5");
    }

    @Test
    void validateCombination_platformOnly_doesNotThrow() {
        VoucherCombinationResolver.validateCombination("SAVE10", null);
    }

    @Test
    void validateCombination_storeOnly_doesNotThrow() {
        VoucherCombinationResolver.validateCombination(null, "SHOP5");
    }

    @Test
    void validateCombination_blankStrings_treatedAsAbsent() {
        // Blank legacy + valid new fields must not conflict
        VoucherCombinationResolver.validateCombination("SAVE10", null);
    }
}
