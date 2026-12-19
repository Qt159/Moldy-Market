package com.moldy.moldymarket.wallet.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record CompleteWithdrawalRequest(
        @NotEmpty
        @Size(max = 5)
        List<UUID> fileIds,

        @Size(max = 255)
        String note
) {
}
