package com.moldy.moldymarket.common.ratelimit;

import java.time.Duration;

public enum RateLimitPolicy {
    LOGIN_PER_IP(30, Duration.ofMinutes(5)),
    LOGIN_PER_ACCOUNT(10, Duration.ofMinutes(15)),
    REGISTER_PER_IP(5, Duration.ofMinutes(1)),
    PRODUCT_CREATE(10, Duration.ofMinutes(1)),
    SUGGEST_PER_IP(60, Duration.ofMinutes(1)),
    SEARCH_PER_IP(120, Duration.ofMinutes(1)),
    CHAT_SEND(60, Duration.ofMinutes(1)),
    FILE_UPLOAD_START(30, Duration.ofMinutes(1)),
    FILE_UPLOAD_CONFIRM(30, Duration.ofMinutes(1)),
    OTP_SEND_PER_IP(10, Duration.ofMinutes(10)),
    OTP_SEND_PER_EMAIL(5, Duration.ofHours(1)),
    OTP_VERIFY_PER_IP(30, Duration.ofMinutes(5)),
    OTP_VERIFY_PER_EMAIL(10, Duration.ofMinutes(15)),
    ;

    private final int capacity;
    private final Duration period;

    RateLimitPolicy(int capacity, Duration period) {
        this.capacity = capacity;
        this.period = period;
    }

    public int capacity() { return capacity; }
    public Duration period() { return period; }

}
