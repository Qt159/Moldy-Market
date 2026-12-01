package com.moldy.moldymarket.notification.config;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("prod")
public class NotificationProductionConfiguration {
    private final boolean outboxEnabled;

    public NotificationProductionConfiguration(
            @Value("${notifications.outbox.enabled}") boolean outboxEnabled) {
        this.outboxEnabled = outboxEnabled;
    }

    @PostConstruct
    void requireOutboxEnabled() {
        if (!outboxEnabled) {
            throw new IllegalStateException("Notification outbox must be enabled in the prod profile");
        }
    }
}
