package com.moldy.moldymarket.common.util;

import java.util.Locale;

public final class LikePatternUtils {

    public static final char ESCAPE_CHAR = '\\';

    private LikePatternUtils() {}

    /**
     * Converts a raw user search string into a lowercased SQL LIKE contains pattern ({@code %...%}),
     * escaping {@code \}, {@code %}, and {@code _} with {@code \}.
     * Callers must pair this with {@code ESCAPE '\\'} in JPQL or {@code '\\'} in JPA Criteria.
     *
     * @return escaped {@code %pattern%}, or {@code null} when {@code raw} is null or blank
     */
    public static String toContainsPattern(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String escaped = trimmed.toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }
}
