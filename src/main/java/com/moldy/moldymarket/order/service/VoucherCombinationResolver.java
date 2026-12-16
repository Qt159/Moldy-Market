package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;

// check multi voucher có hợp lệ hết ko
public final class VoucherCombinationResolver {

    private VoucherCombinationResolver() {}

    public static boolean hasAnyVoucher(String platformCode, String storeCode) {
        return notBlank(platformCode) || notBlank(storeCode);
    }

 
    public static void validateCombination(String platformCode, String storeCode) {
        if (notBlank(platformCode) && notBlank(storeCode)
                && platformCode.trim().equalsIgnoreCase(storeCode.trim())) {
            throw new AppException(ErrorCode.INVALID_VOUCHER_COMBINATION,
                    "The same voucher cannot be applied as both platform and store voucher");
        }
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }
}
