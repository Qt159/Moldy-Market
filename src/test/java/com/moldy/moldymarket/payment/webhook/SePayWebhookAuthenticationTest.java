package com.moldy.moldymarket.payment.webhook;

import com.moldy.moldymarket.payment.config.SePayProperties;
import com.moldy.moldymarket.payment.observability.PaymentMetrics;
import com.moldy.moldymarket.payment.webhook.sepay.SePayWebhookVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Comprehensive test suite for PAY-001: Webhook Authentication
 * Tests all authentication modes, missing credentials, invalid signatures, and replay protection.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("PAY-001: SePay Webhook Authentication")
class SePayWebhookAuthenticationTest {

    private SePayProperties properties;
    private PaymentMetrics metrics;
    private Environment environment;

    @BeforeEach
    void setUp() {
        properties = new SePayProperties();
        properties.getBank().setAccount("1234567890");
        metrics = mock(PaymentMetrics.class);
        environment = mock(Environment.class);
        lenient().when(environment.acceptsProfiles(any(Profiles.class))).thenReturn(false);
    }

    private SePayWebhookVerifier buildVerifier(SePayProperties props) throws Exception {
        SePayWebhookVerifier verifier = new SePayWebhookVerifier(environment, metrics);
        setField(verifier, "hmacSecret", props.getWebhook().getSecretKey());
        setField(verifier, "apiKey", props.getWebhook().getApiKey());
        setField(verifier, "authMode", props.getWebhook().getAuthMode());
        setField(verifier, "timestampToleranceSeconds", props.getWebhook().getTimestampToleranceSeconds());
        setField(verifier, "replayProtectionEnabled", props.getWebhook().isReplayProtectionEnabled());
        setField(verifier, "requireAuthOnStartup", props.getWebhook().getRequireAuthOnStartup());
        setField(verifier, "receivingAccount", props.getBank().getAccount());
        verifier.validateConfiguration();
        return verifier;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    @Test
    @DisplayName("Should reject webhook when API key is missing in API_KEY mode")
    void rejectMissingApiKeyInApiKeyMode() throws Exception {
        properties.getWebhook().setAuthMode(SePayProperties.WebhookAuthMode.API_KEY);
        properties.getWebhook().setApiKey("");
        properties.getWebhook().setRequireAuthOnStartup(true);

        SePayWebhookVerifier verifier = new SePayWebhookVerifier(environment, metrics);
        setField(verifier, "hmacSecret", "");
        setField(verifier, "apiKey", "");
        setField(verifier, "authMode", SePayProperties.WebhookAuthMode.API_KEY);
        setField(verifier, "timestampToleranceSeconds", 300L);
        setField(verifier, "replayProtectionEnabled", false);
        setField(verifier, "requireAuthOnStartup", true);
        setField(verifier, "receivingAccount", "1234567890");

        assertThatThrownBy(verifier::validateConfiguration)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SEPAY_WEBHOOK_API_KEY");
    }

    @Test
    @DisplayName("Should reject webhook when HMAC secret is missing in HMAC mode")
    void rejectMissingHmacSecretInHmacMode() throws Exception {
        SePayWebhookVerifier verifier = new SePayWebhookVerifier(environment, metrics);
        setField(verifier, "hmacSecret", "");
        setField(verifier, "apiKey", "");
        setField(verifier, "authMode", SePayProperties.WebhookAuthMode.HMAC);
        setField(verifier, "timestampToleranceSeconds", 300L);
        setField(verifier, "replayProtectionEnabled", false);
        setField(verifier, "requireAuthOnStartup", true);
        setField(verifier, "receivingAccount", "1234567890");

        assertThatThrownBy(verifier::validateConfiguration)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SEPAY_WEBHOOK_SECRET_KEY");
    }

    @Test
    @DisplayName("Should reject webhook when both credentials missing in AUTO mode")
    void rejectBothCredentialsMissingInAutoMode() throws Exception {
        SePayWebhookVerifier verifier = new SePayWebhookVerifier(environment, metrics);
        setField(verifier, "hmacSecret", "");
        setField(verifier, "apiKey", "");
        setField(verifier, "authMode", SePayProperties.WebhookAuthMode.AUTO);
        setField(verifier, "timestampToleranceSeconds", 300L);
        setField(verifier, "replayProtectionEnabled", false);
        setField(verifier, "requireAuthOnStartup", true);
        setField(verifier, "receivingAccount", "1234567890");

        assertThatThrownBy(verifier::validateConfiguration)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("authentication is disabled");
    }

    @Test
    @DisplayName("Should reject webhook when receiving account is placeholder")
    void rejectPlaceholderReceivingAccount() throws Exception {
        SePayWebhookVerifier verifier = new SePayWebhookVerifier(environment, metrics);
        setField(verifier, "hmacSecret", "");
        setField(verifier, "apiKey", "valid-key");
        setField(verifier, "authMode", SePayProperties.WebhookAuthMode.AUTO);
        setField(verifier, "timestampToleranceSeconds", 300L);
        setField(verifier, "replayProtectionEnabled", false);
        setField(verifier, "requireAuthOnStartup", true);
        setField(verifier, "receivingAccount", "0000000000");

        assertThatThrownBy(verifier::validateConfiguration)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("placeholder SePay bank receiving account");
    }

    @Test
    @DisplayName("Should accept valid API key")
    void acceptValidApiKey() throws Exception {
        properties.getWebhook().setAuthMode(SePayProperties.WebhookAuthMode.API_KEY);
        properties.getWebhook().setApiKey("test-api-key-123");
        SePayWebhookVerifier verifier = buildVerifier(properties);

        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Apikey test-api-key-123");

        assertThatCode(() -> verifier.verify("{\"test\":\"data\"}", headers))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Should reject invalid API key")
    void rejectInvalidApiKey() throws Exception {
        properties.getWebhook().setAuthMode(SePayProperties.WebhookAuthMode.API_KEY);
        properties.getWebhook().setApiKey("correct-key");
        SePayWebhookVerifier verifier = buildVerifier(properties);

        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Apikey wrong-key");

        assertThatThrownBy(() -> verifier.verify("{\"test\":\"data\"}", headers))
                .isInstanceOf(com.moldy.moldymarket.common.exception.AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", com.moldy.moldymarket.common.exception.ErrorCode.WEBHOOK_UNAUTHORIZED);

        verify(metrics).recordWebhookAuthFailed();
    }

    @Test
    @DisplayName("Should accept valid HMAC signature")
    void acceptValidHmacSignature() throws Exception {
        String secret = "test-hmac-secret";
        properties.getWebhook().setAuthMode(SePayProperties.WebhookAuthMode.HMAC);
        properties.getWebhook().setSecretKey(secret);
        SePayWebhookVerifier verifier = buildVerifier(properties);

        String rawBody = "{\"id\":12345,\"gateway\":\"MB\",\"accountNumber\":\"1234567890\"}";
        long timestamp = Instant.now().getEpochSecond();
        String signature = computeHmacSignature(secret, timestamp, rawBody);

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-SePay-Signature", "sha256=" + signature);
        headers.set("X-SePay-Timestamp", String.valueOf(timestamp));

        assertThatCode(() -> verifier.verify(rawBody, headers))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Should reject HMAC signature with tampered body")
    void rejectTamperedBody() throws Exception {
        String secret = "test-hmac-secret";
        properties.getWebhook().setAuthMode(SePayProperties.WebhookAuthMode.HMAC);
        properties.getWebhook().setSecretKey(secret);
        SePayWebhookVerifier verifier = buildVerifier(properties);

        String originalBody = "{\"id\":12345,\"amount\":100000}";
        String tamperedBody = "{\"id\":12345,\"amount\":999999}";
        long timestamp = Instant.now().getEpochSecond();
        String signature = computeHmacSignature(secret, timestamp, originalBody);

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-SePay-Signature", "sha256=" + signature);
        headers.set("X-SePay-Timestamp", String.valueOf(timestamp));

        assertThatThrownBy(() -> verifier.verify(tamperedBody, headers))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("401");

        verify(metrics).recordWebhookAuthFailed();
    }

    @Test
    @DisplayName("Should reject HMAC with timestamp outside tolerance window")
    void rejectExpiredTimestamp() throws Exception {
        String secret = "test-hmac-secret";
        properties.getWebhook().setAuthMode(SePayProperties.WebhookAuthMode.HMAC);
        properties.getWebhook().setSecretKey(secret);
        properties.getWebhook().setTimestampToleranceSeconds(300);
        SePayWebhookVerifier verifier = buildVerifier(properties);

        String rawBody = "{\"id\":12345}";
        long expiredTimestamp = Instant.now().getEpochSecond() - 400;
        String signature = computeHmacSignature(secret, expiredTimestamp, rawBody);

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-SePay-Signature", "sha256=" + signature);
        headers.set("X-SePay-Timestamp", String.valueOf(expiredTimestamp));

        assertThatThrownBy(() -> verifier.verify(rawBody, headers))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("401");

        verify(metrics).recordWebhookAuthFailed();
    }

    @Test
    @DisplayName("Should detect replay attack when replay protection enabled")
    void detectReplayAttack() throws Exception {
        String secret = "test-hmac-secret";
        properties.getWebhook().setAuthMode(SePayProperties.WebhookAuthMode.HMAC);
        properties.getWebhook().setSecretKey(secret);
        properties.getWebhook().setReplayProtectionEnabled(true);
        SePayWebhookVerifier verifier = buildVerifier(properties);

        String rawBody = "{\"id\":12345}";
        long timestamp = Instant.now().getEpochSecond();
        String signature = computeHmacSignature(secret, timestamp, rawBody);

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-SePay-Signature", "sha256=" + signature);
        headers.set("X-SePay-Timestamp", String.valueOf(timestamp));

        assertThatCode(() -> verifier.verify(rawBody, headers))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> verifier.verify(rawBody, headers))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("401");

        verify(metrics).recordWebhookAuthFailed();
    }

    @Test
    @DisplayName("Should accept either HMAC or API key in AUTO mode")
    void acceptBothAuthMethodsInAutoMode() throws Exception {
        properties.getWebhook().setAuthMode(SePayProperties.WebhookAuthMode.AUTO);
        properties.getWebhook().setApiKey("valid-api-key");
        properties.getWebhook().setSecretKey("valid-hmac-secret");
        SePayWebhookVerifier verifier = buildVerifier(properties);

        HttpHeaders apiKeyHeaders = new HttpHeaders();
        apiKeyHeaders.set("Authorization", "Apikey valid-api-key");
        assertThatCode(() -> verifier.verify("{\"test\":1}", apiKeyHeaders))
                .doesNotThrowAnyException();

        String rawBody = "{\"test\":2}";
        long timestamp = Instant.now().getEpochSecond();
        String signature = computeHmacSignature("valid-hmac-secret", timestamp, rawBody);
        HttpHeaders hmacHeaders = new HttpHeaders();
        hmacHeaders.set("X-SePay-Signature", "sha256=" + signature);
        hmacHeaders.set("X-SePay-Timestamp", String.valueOf(timestamp));
        assertThatCode(() -> verifier.verify(rawBody, hmacHeaders))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Should reject missing Authorization header in API_KEY mode")
    void rejectMissingAuthorizationHeader() throws Exception {
        properties.getWebhook().setAuthMode(SePayProperties.WebhookAuthMode.API_KEY);
        properties.getWebhook().setApiKey("valid-key");
        SePayWebhookVerifier verifier = buildVerifier(properties);

        HttpHeaders headers = new HttpHeaders();

        assertThatThrownBy(() -> verifier.verify("{\"test\":1}", headers))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("401");
    }

    private String computeHmacSignature(String secret, long timestamp, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String payload = timestamp + "." + body;
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
