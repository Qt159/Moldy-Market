
package com.moldy.moldymarket.payment.webhook;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.payment.webhook.sepay.SePayWebhookVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.*;

@DisplayName("SePay Webhook Authentication")
class SePayWebhookAuthenticationTest {

    private static final String API_KEY = "test-api-key";
    private static final String HMAC_SECRET = "test-hmac-secret";

    private SePayWebhookVerifier verifier;

    @BeforeEach
    void setUp() throws Exception {
        verifier = new SePayWebhookVerifier();

        setField(verifier, "apiKey", API_KEY);
        setField(verifier, "hmacSecret", HMAC_SECRET);
    }

    private static void setField(
            Object target,
            String fieldName,
            Object value
    ) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    @DisplayName("Should accept valid API key")
    void shouldAcceptValidApiKey() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "Apikey " + API_KEY);

        assertThatCode(() ->
                verifier.verify("{\"test\":1}", headers)
        ).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Should reject invalid API key")
    void shouldRejectInvalidApiKey() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "Apikey wrong-key");

        assertThatThrownBy(() ->
                verifier.verify("{\"test\":1}", headers)
        ).isInstanceOf(AppException.class);
    }

    @Test
    @DisplayName("Should reject missing API key")
    void shouldRejectMissingApiKey() {
        HttpHeaders headers = new HttpHeaders();

        assertThatThrownBy(() ->
                verifier.verify("{\"test\":1}", headers)
        ).isInstanceOf(AppException.class);
    }

    @Test
    @DisplayName("Should accept valid HMAC signature")
    void shouldAcceptValidHmacSignature() throws Exception {
        String rawBody = "{\"id\":12345,\"amount\":100000}";
        long timestamp = Instant.now().getEpochSecond();

        String signature = computeSignature(
                HMAC_SECRET,
                timestamp,
                rawBody
        );

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-SePay-Signature", "sha256=" + signature);
        headers.set("X-SePay-Timestamp", String.valueOf(timestamp));

        assertThatCode(() ->
                verifier.verify(rawBody, headers)
        ).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Should reject tampered request body")
    void shouldRejectTamperedBody() throws Exception {
        String originalBody = "{\"amount\":100000}";
        String tamperedBody = "{\"amount\":999999}";

        long timestamp = Instant.now().getEpochSecond();

        String signature = computeSignature(
                HMAC_SECRET,
                timestamp,
                originalBody
        );

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-SePay-Signature", "sha256=" + signature);
        headers.set("X-SePay-Timestamp", String.valueOf(timestamp));

        assertThatThrownBy(() ->
                verifier.verify(tamperedBody, headers)
        ).isInstanceOf(AppException.class);
    }

    @Test
    @DisplayName("Should reject expired timestamp")
    void shouldRejectExpiredTimestamp() throws Exception {
        String rawBody = "{\"id\":12345}";

        long timestamp = Instant.now().getEpochSecond() - 400;

        String signature = computeSignature(
                HMAC_SECRET,
                timestamp,
                rawBody
        );

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-SePay-Signature", "sha256=" + signature);
        headers.set("X-SePay-Timestamp", String.valueOf(timestamp));

        assertThatThrownBy(() ->
                verifier.verify(rawBody, headers)
        ).isInstanceOf(AppException.class);
    }

    @Test
    @DisplayName("Should reject HMAC request without timestamp")
    void shouldRejectMissingTimestamp() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-SePay-Signature", "sha256=invalid");

        assertThatThrownBy(() ->
                verifier.verify("{\"id\":12345}", headers)
        ).isInstanceOf(AppException.class);
    }

    @Test
    @DisplayName("Should reject malformed API key authorization scheme")
    void shouldRejectMalformedAuthorization() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + API_KEY);

        assertThatThrownBy(() ->
                verifier.verify("{\"test\":1}", headers)
        ).isInstanceOf(AppException.class);
    }

    private static String computeSignature(
            String secret,
            long timestamp,
            String body
    ) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");

        mac.init(new SecretKeySpec(
                secret.getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"
        ));

        String payload = timestamp + "." + body;

        return HexFormat.of().formatHex(
                mac.doFinal(payload.getBytes(StandardCharsets.UTF_8))
        );
    }
}
