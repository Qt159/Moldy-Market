package com.moldy.moldymarket.wallet.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record SubmitEvidenceRequest(
        @NotBlank
        String referenceType,
        @NotBlank
        String referenceId,
        @Size(max = 255)
        String note,
        @NotEmpty @Size(max = 5)
        List<UUID> fileIds
) {
}
