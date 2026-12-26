BEGIN;
SET LOCAL lock_timeout = '5s';

-- Older Hibernate-created databases can restrict string enums with CHECKs.
-- Leave databases without those checks unchanged.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'admin_audit_entries'::regclass
               AND conname = 'admin_audit_entries_action_check' AND contype = 'c') THEN
        ALTER TABLE admin_audit_entries DROP CONSTRAINT admin_audit_entries_action_check;
        ALTER TABLE admin_audit_entries ADD CONSTRAINT admin_audit_entries_action_check
            CHECK (action IN ('PRODUCT_REMOVE', 'PRODUCT_RESTORE', 'USER_LOCK', 'USER_UNLOCK',
                'APPRAISER_APPROVE', 'APPRAISER_REJECT', 'APPRAISER_SUSPEND', 'APPRAISER_RESUME',
                'ORDER_COD_COLLECT', 'ORDER_ADMIN_CANCEL', 'PAYMENT_TX_REFUND', 'PRODUCT_REPORT_REMOVE',
                'PRODUCT_REPORT_DISMISS', 'WITHDRAWAL_ACCOUNT_VIEW'));
    END IF;
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'payment_transactions'::regclass
               AND conname = 'payment_transactions_match_status_check' AND contype = 'c') THEN
        ALTER TABLE payment_transactions DROP CONSTRAINT payment_transactions_match_status_check;
        ALTER TABLE payment_transactions ADD CONSTRAINT payment_transactions_match_status_check
            CHECK (match_status IN ('MATCHED', 'UNMATCHED', 'INVALID_REFERENCE', 'ACCOUNT_MISMATCH',
                'AMOUNT_MISMATCH', 'LATE', 'DUPLICATE', 'IGNORED', 'REFUNDED'));
    END IF;
END $$;
COMMIT;
