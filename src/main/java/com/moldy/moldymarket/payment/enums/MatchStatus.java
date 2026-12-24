package com.moldy.moldymarket.payment.enums;

public enum MatchStatus {
    MATCHED,
    UNMATCHED,
    INVALID_REFERENCE,
    ACCOUNT_MISMATCH,
    AMOUNT_MISMATCH,
    LATE,
    DUPLICATE,
    IGNORED,
    REFUNDED
}
