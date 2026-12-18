package com.moldy.moldymarket.order.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record CompleteBankTransferRequest(
        @NotEmpty(message = "At least one evidence file is required")
        @Size(min = 1, max = 5, message = "Evidence must contain between 1 and 5 files")
        List<@NotNull UUID> fileIds,

        @Size(max = 255, message = "Note must not exceed 255 characters")
        String note
) {
}
