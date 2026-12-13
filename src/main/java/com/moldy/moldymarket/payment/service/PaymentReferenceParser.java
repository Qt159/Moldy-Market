package com.moldy.moldymarket.payment.service;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts Moldy Market payment references ({@code MM[A-Z0-9]{8}}) from bank transfer fields
 * without guessing ambiguous/incomplete tokens.
 */
public final class PaymentReferenceParser {

    private static final Pattern STRICT_BOUNDARY_PATTERN =
            Pattern.compile("(?<![A-Z0-9])MM[A-Z0-9]{8}(?![A-Z0-9])");
    private static final Pattern EMBEDDED_PATTERN =
            Pattern.compile("MM[A-Z0-9]{8}");
    private static final Pattern SEPARATED_TOKEN_PATTERN =
            Pattern.compile("(?<![A-Z0-9])M[-_.\\s]*M(?:[-_.\\s]*[A-Z0-9]){8}(?![A-Z0-9])");

    private PaymentReferenceParser() {
    }

    public enum Status {
        VALID,
        INVALID,
        MISSING
    }

    public record ParseResult(Status status, String reference) {
        public boolean hasValidReference() {
            return status == Status.VALID && reference != null;
        }
    }

    public static ParseResult parse(String providerCode, String content, String description) {
        String fromCode = extractFromText(providerCode);
        if (fromCode != null) {
            return new ParseResult(Status.VALID, fromCode);
        }

        String fromContent = extractFromText(content);
        if (fromContent != null) {
            return new ParseResult(Status.VALID, fromContent);
        }

        String fromDescription = extractFromText(description);
        if (fromDescription != null) {
            return new ParseResult(Status.VALID, fromDescription);
        }

        if (hasMalformedProviderReference(providerCode)
                || hasMalformedReferenceCandidate(content)
                || hasMalformedReferenceCandidate(description)) {
            return new ParseResult(Status.INVALID, normalizeRawCode(providerCode));
        }

        return new ParseResult(Status.MISSING, null);
    }

    static String extractFromText(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.toUpperCase(Locale.ROOT);

        Matcher boundary = STRICT_BOUNDARY_PATTERN.matcher(upper);
        if (boundary.find()) {
            return boundary.group();
        }

        Matcher separated = SEPARATED_TOKEN_PATTERN.matcher(upper);
        if (separated.find()) {
            String compact = separated.group().replaceAll("[^A-Z0-9]", "");
            if (compact.length() == 10 && EMBEDDED_PATTERN.matcher(compact).matches()) {
                return compact;
            }
        }

        Matcher embedded = EMBEDDED_PATTERN.matcher(upper);
        if (embedded.find()) {
            // Only extract embedded code if the contiguous token ends after 10 chars or starts after prefix like SEVQR
            int end = embedded.end();
            if (end == upper.length() || !Character.isLetterOrDigit(upper.charAt(end))) {
                return embedded.group();
            }
        }
        return null;
    }

    private static boolean hasMalformedProviderReference(String providerCode) {
        return providerCode != null && !providerCode.isBlank();
    }

    private static boolean hasMalformedReferenceCandidate(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String upper = text.toUpperCase(Locale.ROOT);
        return upper.matches(".*(?<![A-Z0-9])MM[-_.\\s]?[A-Z0-9]{1,7}(?![A-Z0-9]).*")
                || upper.matches(".*(?<![A-Z0-9])MM[A-Z0-9]{9,}(?![A-Z0-9]).*");
    }

    private static String normalizeRawCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.strip().toUpperCase(Locale.ROOT);
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }
}
