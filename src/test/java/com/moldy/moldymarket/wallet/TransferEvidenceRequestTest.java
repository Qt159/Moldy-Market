package com.moldy.moldymarket.wallet;

import com.moldy.moldymarket.order.dto.request.CompleteBankTransferRequest;
import com.moldy.moldymarket.wallet.dto.request.CompleteWithdrawalRequest;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TransferEvidenceRequestTest {
    @Test
    void settlementsAndWithdrawalsHaveTheSameProofAndNoteLimits() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (int count : new int[]{0, 1, 5, 6}) {
                var files = Stream.generate(UUID::randomUUID).limit(count).toList();
                for (int length : new int[]{255, 256}) {
                    var note = "a".repeat(length);
                    boolean valid = count >= 1 && count <= 5 && length <= 255;
                    assertThat(validator.validate(new CompleteBankTransferRequest(files, note)).isEmpty())
                            .as("settlement, %d files and %d characters", count, length).isEqualTo(valid);
                    assertThat(validator.validate(new CompleteWithdrawalRequest(files, note)).isEmpty())
                            .as("withdrawal, %d files and %d characters", count, length).isEqualTo(valid);
                }
            }
        }
    }
}
