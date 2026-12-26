package com.moldy.moldymarket.user.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LockUserRequest(
        @NotBlank(message = "Lock reason is required")
        @Size(min = 10, max = 500, message = "Lock reason must be between 10 and 500 characters")
        String reason,

        @Min(value = 1, message = "Lock duration must be at least 1 minute")
        @Max(value = 365 * 24 * 60, message = "Lock duration must be at most 365 days")
        Integer durationMinutes
) {
}
