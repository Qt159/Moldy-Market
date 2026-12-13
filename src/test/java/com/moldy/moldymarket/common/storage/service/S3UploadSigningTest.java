package com.moldy.moldymarket.common.storage.service;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class S3UploadSigningTest {
    @Test
    void signsTheDeclaredLengthWithoutContactingS3() {
        try (S3Presigner presigner = S3Presigner.builder()
                .region(Region.AP_SOUTH_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                        "test-access-key", "test-signing-secret")))
                .build()) {
            var signed = presigner.presignPutObject(put -> put.signatureDuration(Duration.ofMinutes(5))
                    .putObjectRequest(object -> object.bucket("audit-test-bucket")
                            .key("image.png").contentType("image/png").contentLength(42L)));

            assertThat(signed.signedHeaders()).containsKey("content-length");
            assertThat(signed.signedHeaders().get("content-length")).containsExactly("42");
        }
    }
}
