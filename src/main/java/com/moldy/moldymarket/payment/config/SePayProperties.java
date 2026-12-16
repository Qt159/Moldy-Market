package com.moldy.moldymarket.payment.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@ConfigurationProperties(prefix = "se-pay")
public class SePayProperties {

    private Bank bank = new Bank();
    private Webhook webhook = new Webhook();
    private Api api = new Api();

    public enum WebhookAuthMode {
        AUTO,
        API_KEY,
        HMAC
    }

    @Getter
    @Setter
    public static class Bank {
        private String account = "";
        private String name = "";
        private List<String> subAccounts = new ArrayList<>();
    }

    @Getter
    @Setter
    public static class Webhook {
        private String secretKey = "";
        private String apiKey = "";
        private WebhookAuthMode authMode = WebhookAuthMode.AUTO;
        private long timestampToleranceSeconds = 300;
        private boolean replayProtectionEnabled = false;
        private Boolean requireAuthOnStartup = true; // Default true for production safety
    }

    @Getter
    @Setter
    public static class Api {
        private String baseUrl = "https://my.sepay.vn/userapi";
        private String token = "";
        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration readTimeout = Duration.ofSeconds(10);
        private int maxRetries = 3;
        private Duration initialRetryDelay = Duration.ofSeconds(1);
    }
}
