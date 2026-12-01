package com.moldy.moldymarket.common.storage.service;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.s3.model.S3Exception;

import static org.assertj.core.api.Assertions.assertThat;

class S3FileStorageErrorClassificationTest {

    @Test
    void distinguishesMissingObjectFromMissingBucketAndOtherStorageErrors() {
        assertThat(S3FileStorageService.isMissingObject(s3Error("NoSuchKey", 404))).isTrue();
        assertThat(S3FileStorageService.isMissingObject(s3Error("NoSuchBucket", 404))).isFalse();
        assertThat(S3FileStorageService.isMissingObject(s3Error("AccessDenied", 403))).isFalse();
        assertThat(S3FileStorageService.isMissingObject(s3Error(null, 404))).isFalse();
    }

    private S3Exception s3Error(String code, int status) {
        S3Exception.Builder builder = S3Exception.builder().statusCode(status);
        if (code != null) {
            builder.awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build());
        }
        return (S3Exception) builder.build();
    }
}
