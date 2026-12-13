package com.moldy.moldymarket.payment.observability;

public final class PaymentLogEvents {

    private PaymentLogEvents() {
    }

    public static final String SEPAY_WEBHOOK_RECEIVED = "SEPAY_WEBHOOK_RECEIVED";
    public static final String SEPAY_WEBHOOK_VERIFIED = "SEPAY_WEBHOOK_VERIFIED";
    public static final String SEPAY_WEBHOOK_REJECTED = "SEPAY_WEBHOOK_REJECTED";
    public static final String PAYMENT_MATCHED = "PAYMENT_MATCHED";
    public static final String PAYMENT_UNMATCHED = "PAYMENT_UNMATCHED";
    public static final String PAYMENT_AMOUNT_MISMATCH = "PAYMENT_AMOUNT_MISMATCH";
    public static final String PAYMENT_ACCOUNT_MISMATCH = "PAYMENT_ACCOUNT_MISMATCH";
    public static final String PAYMENT_PROCESSING_FAILED = "PAYMENT_PROCESSING_FAILED";
    public static final String PAYMENT_SUCCESSFUL = "PAYMENT_SUCCESSFUL";
    public static final String PAYMENT_DUPLICATE = "PAYMENT_DUPLICATE";
    public static final String PAYMENT_RECONCILIATION_STARTED = "PAYMENT_RECONCILIATION_STARTED";
    public static final String PAYMENT_RECONCILIATION_COMPLETED = "PAYMENT_RECONCILIATION_COMPLETED";
    public static final String PAYMENT_RECONCILIATION_FAILED = "PAYMENT_RECONCILIATION_FAILED";
}
