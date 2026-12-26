package com.moldy.moldymarket.order.dto.response;

import com.moldy.moldymarket.wallet.dto.response.TransferEvidenceResponse;

public record AdminSettlementDetailResponse(
        AdminSettlementResponse settlement,
        TransferEvidenceResponse evidence,
        boolean storeSettlement,
        String invalidBankReason
) {
}
