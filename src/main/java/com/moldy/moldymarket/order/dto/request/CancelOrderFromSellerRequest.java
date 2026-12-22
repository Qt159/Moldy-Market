package com.moldy.moldymarket.order.dto.request;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.moldy.moldymarket.order.enums.CancelReasonCode;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CancelOrderFromSellerRequest(

        @NotNull(message = "Cancellation reason is required")
        CancelReasonCode reasonCode,

        @Size(
                max = 500,
                message = "Cancellation explanation must not exceed 500 characters"
        )
        String reason

) {

    public CancelOrderFromSellerRequest {
        if (reason != null) {
            reason = reason.strip();

            if (reason.isBlank()) {
                reason = null;
            }
        }
    }

    @JsonIgnore
    @AssertTrue(
            message = "Please provide at least 10 characters when selecting OTHER"
    )
    public boolean isReasonValid() {
        if (reasonCode != CancelReasonCode.OTHER) {
            return true;
        }

        return reason != null && reason.length() >= 10;
    }
}
