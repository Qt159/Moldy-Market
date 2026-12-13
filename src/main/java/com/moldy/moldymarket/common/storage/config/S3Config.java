package com.moldy.moldymarket.common.storage.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;

@Configuration
@EnableConfigurationProperties(S3Properties.class)
public class S3Config {
    private static final URI LOCAL_ENDPOINT = URI.create("http://127.0.0.1:8333");
    private static final StaticCredentialsProvider LOCAL_CREDENTIALS = StaticCredentialsProvider.create(
            AwsBasicCredentials.create("moldy-local", "moldy-local-s3-dev-only"));

    private final boolean localS3;

    public S3Config(Environment environment, @Value("${app.storage.local-s3:false}") boolean localS3) {
        this.localS3 = localS3 && environment.acceptsProfiles(Profiles.of("local & !prod"));
    }

    @Bean
    public S3Client s3Client(S3Properties properties) {
        var builder = S3Client.builder().region(Region.of(properties.getRegion()));
        if (localS3) {
            return builder.endpointOverride(LOCAL_ENDPOINT).forcePathStyle(true)
                    .credentialsProvider(LOCAL_CREDENTIALS).build();
        }
        return builder.credentialsProvider(DefaultCredentialsProvider.create()).build();
    }

    @Bean
    public S3Presigner s3Presigner(S3Properties properties) {
        var builder = S3Presigner.builder().region(Region.of(properties.getRegion()));
        if (localS3) {
            return builder.endpointOverride(LOCAL_ENDPOINT)
                    .serviceConfiguration(S3Configuration.builder()
                            .pathStyleAccessEnabled(true).checksumValidationEnabled(false).build())
                    .credentialsProvider(LOCAL_CREDENTIALS).build();
        }
        return builder.credentialsProvider(DefaultCredentialsProvider.create()).build();
    }
}
