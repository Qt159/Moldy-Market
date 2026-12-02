package com.moldy.moldymarket.payment.webhook.sepay;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

@Slf4j
@Component
public class SePayWebhookVerifier {
    private static final long TOLERANCE_SECONDS = 300;
    private static final String API_KEY_PREFIX = "apikey ";

    @Value("${sePay.webhook.secret-key:}")
    private String hmacSecret;

    @Value("${sePay.webhook.api-key:}")
    private String apiKey;

    public void verify(String rawBody, HttpHeaders headers) {
        String signature = headers.getFirst("X-SePay-Signature");
        if (signature != null) {
            if (isBlank(hmacSecret)) {
                log.warn("SePay webhook rejected: HMAC signature present but sePay.webhook.secret-key is blank");
                throw unauthorized();
            }
            verifyKey(rawBody, signature, headers.getFirst("X-SePay-Timestamp"));
            return;
        }

        String authorization = headers.getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization != null) {
            verifyApiKey(authorization);
            return;
        }

        log.warn("SePay webhook rejected: missing X-SePay-Signature and Authorization headers");
        throw unauthorized();
    }

    private void verifyApiKey(String authorization) {
        String expected = !isBlank(apiKey)
                ? apiKey.trim()
                : (!isBlank(hmacSecret) ? hmacSecret.trim() : "");
        if (expected.isEmpty()) {
            log.warn("SePay webhook rejected: Authorization header present but webhook key is not configured");
            throw unauthorized();
        }
        String trimmed = authorization.trim();
        if (trimmed.length() <= API_KEY_PREFIX.length()
                || !trimmed.regionMatches(true, 0, API_KEY_PREFIX, 0, API_KEY_PREFIX.length())) {
            log.warn("SePay webhook rejected: Authorization header does not use Apikey scheme");
            throw unauthorized();
        }
        String provided = trimmed.substring(API_KEY_PREFIX.length()).trim();
        if (provided.isEmpty() || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8))) {
            log.warn("SePay webhook rejected: invalid API key");
            throw unauthorized();
        }
    }

    private void verifyKey(String rawBody, String signature, String timeStamp) {
        if (timeStamp == null) {
            log.warn("SePay webhook rejected: missing X-SePay-Timestamp header");
            throw unauthorized();
        }
        try {
            long ts = Long.parseLong(timeStamp);
            long now = Instant.now().getEpochSecond();
            if (ts < now - TOLERANCE_SECONDS || ts > now + TOLERANCE_SECONDS) {
                log.warn("SePay webhook rejected: timestamp out of tolerance (skewSeconds={})", Math.abs(now - ts));
                throw unauthorized();
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = "sha256=" + HexFormat.of()
                    .formatHex(mac.doFinal((ts + "." + rawBody).getBytes(StandardCharsets.UTF_8)));
            if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8))) {
                log.warn("SePay webhook rejected: HMAC signature mismatch");
                throw unauthorized();
            }

        } catch (NoSuchAlgorithmException | InvalidKeyException | NumberFormatException ex) {
            log.warn("SePay webhook rejected: invalid HMAC parameters ({})", ex.getClass().getSimpleName());
            throw unauthorized();
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static AppException unauthorized() {
        return new AppException(ErrorCode.WEBHOOK_UNAUTHORIZED);
    }
}
