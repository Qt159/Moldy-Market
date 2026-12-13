package com.moldy.moldymarket.wallet.dto.response;

import com.moldy.moldymarket.common.storage.dto.response.MediaViewResponse;
import com.moldy.moldymarket.wallet.enums.EvidenceKind;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record TransferEvidenceResponse(
        UUID id,
        EvidenceKind kind,
        String referenceType,
        String referenceId,
        String note,
        UUID submittedBy,
        String submittedByName,
        Instant submittedAt,
        List<MediaViewResponse> media
)  {
    public TransferEvidenceResponse forUser(){
        return new TransferEvidenceResponse(id, kind, referenceType, referenceId, note, null, null, submittedAt, media);
    }
}
