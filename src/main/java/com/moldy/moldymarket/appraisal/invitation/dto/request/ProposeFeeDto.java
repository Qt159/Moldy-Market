package com.moldy.moldymarket.appraisal.invitation.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

public record ProposeFeeDto(
        @NotNull(message = "Proposed fee is required")
        @DecimalMin(value = "0.01", message = "Proposed fee must be greater than 0")
        BigDecimal proposedFee
) {}
