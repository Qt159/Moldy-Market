package com.moldy.moldymarket.user.dto.request;

import com.moldy.moldymarket.user.validation.BcryptPassword;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SettlementAccountRequest(
        @NotNull Boolean linked,
        @Size(max = 150) @Pattern(regexp = "[^\\p{Cntrl}]+") String bankName,
        @Pattern(regexp = "[0-9]{6,50}") String bankAccountNumber,
        @NotBlank @BcryptPassword String currentPassword,
        boolean detailsConfirmed
) {
    @Override public String toString() {
        return "SettlementAccountRequest[linked=" + linked + "]";
    }
}
