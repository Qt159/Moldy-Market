package com.moldy.moldymarket.payment.webhook.sepay;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.payment.dto.request.PaymentTransactionWebhookRequest;
import com.moldy.moldymarket.payment.enums.TransferType;
import com.moldy.moldymarket.payment.webhook.IncomingTransfer;
import com.moldy.moldymarket.payment.webhook.WebhookProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class SePayWebhookProvider implements WebhookProvider {

    public static final String PROVIDER = "SEPAY";
    private static final DateTimeFormatter SEPAY_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    private final SePayWebhookVerifier verifier;
    private final ObjectMapper objectMapper;

    @Override
    public String name() {
        return "sepay";
    }

    @Override
    public void verify(String rawBody, HttpHeaders headers) {
        try {
            verifier.verify(rawBody, headers);
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() != HttpStatus.UNAUTHORIZED.value()) throw e;
            throw new AppException(ErrorCode.WEBHOOK_UNAUTHORIZED);
        }
    }

    @Override
    public IncomingTransfer parse(String rawBody) {
        PaymentTransactionWebhookRequest r;
        try{
            r = objectMapper.readValue(rawBody, PaymentTransactionWebhookRequest.class);
        }catch (Exception e){
            throw new AppException(ErrorCode.WEBHOOK_INVALID_REQUEST);
        }

        if (r == null || r.id() == null) throw invalid("Missing transaction id");
        if (r.id() <= 0) throw invalid("Received non-positive transaction id");
        String gateway = required(r.gateway(), "gateway");
        if (gateway.length() > 100) throw invalid("gateway exceeds maximum length");
        String account = required(r.accountNumber(), "accountNumber");
        if (r.content() == null) throw invalid("content cannot be null");
        if (r.transferAmount() == null || r.transferAmount().signum() <= 0) {
            throw invalid("transferAmount must be positive");
        }
        if (r.transferAmount().stripTrailingZeros().scale() > 2) {
            throw invalid("transferAmount precision cannot exceed 2 decimal places");
        }
        String direction = required(r.transferType(), "transferType");
        TransferType type;
        if ("in".equalsIgnoreCase(direction)) type = TransferType.IN;
        else if ("out".equalsIgnoreCase(direction)) type = TransferType.OUT;
        else throw invalid("Unsupported transferType");

        return new IncomingTransfer(
                PROVIDER,
                String.valueOf(r.id()),
                parseTime(required(r.transactionDate(), "transactionDate")),
                account,
                gateway,
                blankToNull(r.subAccount()),
                r.content(),
                blankToNull(r.description()),
                blankToNull(r.code()),
                type,
                r.transferAmount(),
                blankToNull(r.referenceCode()),
                rawBody);
    }

    @Override
    public Object successBody() {
        return Map.of("success", true);
    }

    private Instant parseTime(String value){
        try{
            return LocalDateTime.parse(value, SEPAY_TIME).atZone(VIETNAM).toInstant();
        }catch (DateTimeParseException e){
            throw invalid("Invalid transactionDate format");
        }
    }

    private static AppException invalid(String message) {
        return new AppException(ErrorCode.WEBHOOK_INVALID_REQUEST, message);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw invalid(field + " is required");
        return value.strip();
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.strip();
    }
}
