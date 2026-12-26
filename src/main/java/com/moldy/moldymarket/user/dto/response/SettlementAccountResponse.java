package com.moldy.moldymarket.user.dto.response;

import com.moldy.moldymarket.user.entity.User;

public record SettlementAccountResponse(
        boolean linked, String bankName, String maskedAccountNumber, String holderName
) {
    public static SettlementAccountResponse from(User owner) {
        String account = owner.getBankAccountNumber();
        boolean linked = account != null && !account.isBlank()
                && owner.getBankName() != null && !owner.getBankName().isBlank();
        String masked = linked ? "****" + (account.length() > 4 ? account.substring(account.length() - 4) : "") : null;
        return new SettlementAccountResponse(linked, linked ? owner.getBankName() : null, masked, owner.getFullName());
    }
}
