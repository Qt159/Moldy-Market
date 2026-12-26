package com.moldy.moldymarket.wallet.dto.response;

public record AdminWithdrawalDetailResponse(
        WithdrawalResponse withdrawal,
        String bankAccountNumber,
        TransferEvidenceResponse evidence,
        boolean claimed,
        boolean claimedByMe
) {
    @Override
    public String toString() {
        return "AdminWithdrawalDetailResponse[id=" + withdrawal.id() + "]";
    }
}
