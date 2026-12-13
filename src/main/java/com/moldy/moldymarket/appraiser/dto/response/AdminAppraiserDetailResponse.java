package com.moldy.moldymarket.appraiser.dto.response;

import java.time.Instant;

public record AdminAppraiserDetailResponse(
        AppraiserProfileResponse profile,
        String rejectionReason,
        String suspensionReason,
        Instant suspensionUntil
) {}
