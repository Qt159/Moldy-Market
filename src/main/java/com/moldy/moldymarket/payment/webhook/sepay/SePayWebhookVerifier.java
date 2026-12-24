package com.moldy.moldymarket.payment.webhook.sepay;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.payment.config.SePayProperties;
import com.moldy.moldymarket.payment.observability.PaymentMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Authenticates incoming SePay webhooks.
 *
 * <p>Supports three auth modes (configurable via {@code se-pay.webhook.authMode}):
 * <ul>
 *   <li>AUTO — tries HMAC first, falls back to API key</li>
 *   <li>HMAC — requires X-SePay-Signature + X-SePay-Timestamp</li>
 *   <li>API_KEY — requires Authorization: Apikey &lt;key&gt;</li>
 * </ul>
 *
 * <p>Optional in-process replay protection (not a substitute for DB idempotency)
 * is enabled via {@code se-pay.webhook.replayProtectionEnabled=true}.
 */
@Slf4j
@Component
public class SePayWebhookVerifier {

    private static final String API_KEY_PREFIX = "apikey ";
    private static final String PLACEHOLDER_ACCOUNT = "0000000000";

    @Value("${sePay.webhook.secret-key:}")
    private String hmacSecret;

    @Value("${sePay.webhook.api-key:}")
    private String apiKey;

    @Value("${sePay.webhook.auth-mode:AUTO}")
    private SePayProperties.WebhookAuthMode authMode;

    @Value("${sePay.webhook.timestamp-tolerance-seconds:300}")
    private long timestampToleranceSeconds;

    @Value("${sePay.webhook.replay-protection-enabled:false}")
    private boolean replayProtectionEnabled;

    @Value("${sePay.webhook.require-auth-on-startup:true}")
    private Boolean requireAuthOnStartup;

    @Value("${se-pay.bank.account:}")
    private String receivingAccount;

    private final Environment environment;
    private final PaymentMetrics metrics;

    /** In-process nonce cache for replay protection (bounded by JVM restart). */
    private final Set<String> usedNonces = Collections.newSetFromMap(new ConcurrentHashMap<>());

    public SePayWebhookVerifier(Environment environment, PaymentMetrics metrics) {
        this.environment = environment;
        this.metrics = metrics;
    }

    /**
     * Called by Spring {@code @PostConstruct} in production, and manually in tests to validate
     * that credentials are configured before accepting any real traffic.
     */
    public void validateConfiguration() {
        boolean nonProd = environment != null
                && environment.acceptsProfiles(org.springframework.core.env.Profiles.of("test", "local", "dev"));
        if (Boolean.FALSE.equals(requireAuthOnStartup) && nonProd) {
            return;
        }
        if (!Boolean.TRUE.equals(requireAuthOnStartup)) {
            return;
        }

        switch (authMode == null ? SePayProperties.WebhookAuthMode.AUTO : authMode) {
            case HMAC -> {
                if (isBlank(hmacSecret)) {
                    throw new IllegalStateException(
                            "SePay HMAC mode is configured but SEPAY_WEBHOOK_SECRET_KEY is not set");
                }
            }
            case API_KEY -> {
                if (isBlank(apiKey)) {
                    throw new IllegalStateException(
                            "SePay API_KEY mode is configured but SEPAY_WEBHOOK_API_KEY is not set");
                }
            }
            case AUTO -> {
                if (isBlank(hmacSecret) && isBlank(apiKey)) {
                    throw new IllegalStateException(
                            "SePay webhook authentication is disabled: "
                            + "set SEPAY_WEBHOOK_SECRET_KEY or SEPAY_WEBHOOK_API_KEY");
                }
            }
        }

        if (!isBlank(receivingAccount) && PLACEHOLDER_ACCOUNT.equals(receivingAccount.trim())) {
            throw new IllegalStateException(
                    "Detected placeholder SePay bank receiving account (" + PLACEHOLDER_ACCOUNT + "). "
                    + "Set se-pay.bank.account to the real account number before accepting webhooks.");
        }
    }

    public void verify(String rawBody, HttpHeaders headers) {
        String signature = headers.getFirst("X-SePay-Signature");
        String authorization = headers.getFirst(HttpHeaders.AUTHORIZATION);

        SePayProperties.WebhookAuthMode mode =
                authMode == null ? SePayProperties.WebhookAuthMode.AUTO : authMode;

        switch (mode) {
            case HMAC -> {
                if (signature == null) {
                    fail("missing X-SePay-Signature header for HMAC mode");
                }
                verifyHmac(rawBody, signature, headers.getFirst("X-SePay-Timestamp"));
            }
            case API_KEY -> {
                if (authorization == null) {
                    fail("missing Authorization header for API_KEY mode");
                }
                verifyApiKey(authorization);
            }
            case AUTO -> {
                if (signature != null) {
                    verifyHmac(rawBody, signature, headers.getFirst("X-SePay-Timestamp"));
                } else if (authorization != null) {
                    verifyApiKey(authorization);
                } else {
                    fail("missing X-SePay-Signature and Authorization headers");
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private void verifyHmac(String rawBody, String signature, String timestamp) {
        if (isBlank(hmacSecret)) {
            fail("HMAC signature present but webhook secret is not configured");
        }
        if (timestamp == null) {
            fail("missing X-SePay-Timestamp header");
        }
        try {
            long ts = Long.parseLong(timestamp);
            long now = Instant.now().getEpochSecond();
            if (Math.abs(now - ts) > timestampToleranceSeconds) {
                fail("timestamp out of tolerance window (skewSeconds=" + Math.abs(now - ts) + ")");
            }
            if (replayProtectionEnabled) {
                String nonce = ts + ":" + signature;
                if (!usedNonces.add(nonce)) {
                    fail("replay attack detected — nonce already used");
                }
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = "sha256=" + HexFormat.of()
                    .formatHex(mac.doFinal((ts + "." + rawBody).getBytes(StandardCharsets.UTF_8)));

            // Ensure the caller includes the "sha256=" prefix
            String actual = signature.startsWith("sha256=") ? signature : "sha256=" + signature;

            if (!MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    actual.getBytes(StandardCharsets.UTF_8))) {
                fail("HMAC signature mismatch");
            }
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            fail("invalid HMAC parameters: " + e.getClass().getSimpleName());
        } catch (NumberFormatException e) {
            fail("non-numeric timestamp value");
        }
    }

    private void verifyApiKey(String authorization) {
        String expected = isBlank(apiKey) ? "" : apiKey.trim();
        if (expected.isEmpty()) {
            fail("Authorization header present but webhook API key is not configured");
        }
        String trimmed = authorization.trim();
        if (trimmed.length() <= API_KEY_PREFIX.length()
                || !trimmed.regionMatches(true, 0, API_KEY_PREFIX, 0, API_KEY_PREFIX.length())) {
            fail("Authorization header does not use Apikey scheme");
        }
        String provided = trimmed.substring(API_KEY_PREFIX.length()).trim();
        if (provided.isEmpty() || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8))) {
            fail("invalid API key");
        }
    }

    private void fail(String reason) {
        log.warn("SePay webhook rejected: {}", reason);
        if (metrics != null) {
            metrics.recordWebhookAuthFailed();
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Webhook authentication failed");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
