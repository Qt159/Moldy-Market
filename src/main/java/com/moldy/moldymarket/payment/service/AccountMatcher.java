package com.moldy.moldymarket.payment.service;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Normalizes and validates bank receiving account and optional virtual/sub-account numbers.
 */
public final class AccountMatcher {

    private AccountMatcher() {
    }

    public static String normalize(String account) {
        if (account == null || account.isBlank()) {
            return "";
        }
        return account.replaceAll("[\\s-]+", "").toUpperCase(Locale.ROOT);
    }

    public static boolean matches(
            String configuredPrimaryAccount,
            Collection<String> configuredSubAccounts,
            String incomingAccountNumber,
            String incomingSubAccount
    ) {
        String expectedPrimary = normalize(configuredPrimaryAccount);
        if (expectedPrimary.isEmpty()) {
            return false;
        }

        String actualAccount = normalize(incomingAccountNumber);
        if (actualAccount.isEmpty()) {
            return false;
        }

        String actualSub = normalize(incomingSubAccount);
        Set<String> allowedSubs = new LinkedHashSet<>();
        if (configuredSubAccounts != null) {
            for (String sub : configuredSubAccounts) {
                String normalized = normalize(sub);
                if (!normalized.isEmpty()) {
                    allowedSubs.add(normalized);
                }
            }
        }

        boolean primaryMatches = expectedPrimary.equals(actualAccount);
        if (!actualSub.isEmpty()) {
            if (!allowedSubs.isEmpty()) {
                return primaryMatches && allowedSubs.contains(actualSub);
            }
            // If no explicit sub-account whitelist is configured, allow either primary account match
            // or a direct match where the operator stored the VA inside receivingAccount.
            return primaryMatches || expectedPrimary.equals(actualSub);
        }

        return primaryMatches;
    }
}
