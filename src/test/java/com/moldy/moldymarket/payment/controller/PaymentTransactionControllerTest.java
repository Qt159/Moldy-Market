package com.moldy.moldymarket.payment.controller;

import com.moldy.moldymarket.common.exception.GlobalExceptionHandler;
import com.moldy.moldymarket.payment.observability.PaymentMetrics;
import com.moldy.moldymarket.payment.service.PaymentTransactionService;
import com.moldy.moldymarket.payment.webhook.sepay.SePayWebhookProvider;
import com.moldy.moldymarket.payment.webhook.sepay.SePayWebhookVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class PaymentTransactionControllerTest {

    @Mock
    PaymentTransactionService paymentTransactionService;

    MockMvc mockMvc;
    PaymentMetrics metrics;

    @BeforeEach
    void setup() {
        metrics = PaymentMetrics.noop();
        SePayWebhookVerifier verifier = new SePayWebhookVerifier(null, metrics);
        ReflectionTestUtils.setField(verifier, "apiKey", "test-api-key");
        SePayWebhookProvider provider = new SePayWebhookProvider(verifier, new ObjectMapper());
        PaymentTransactionController controller =
                new PaymentTransactionController(List.of(provider), paymentTransactionService, metrics);

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void rejectsMissingOrInvalidAuthWith401() throws Exception {
        mockMvc.perform(post("/api/v1/payment_transactions/webhook/sepay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":1}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("WEBHOOK_UNAUTHORIZED"));

        assertThat(metrics.getWebhookAuthFailedCount()).isEqualTo(1L);
    }

    @Test
    void rejectsNullGatewayWith400InsteadOf409DatabaseConstraintViolation() throws Exception {
        String body = """
                {"id":101,"transactionDate":"2026-12-10 10:00:00","accountNumber":"0123456789",
                 "content":"MM12345678","transferType":"in","transferAmount":50000}
                """;

        mockMvc.perform(post("/api/v1/payment_transactions/webhook/sepay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, "Apikey test-api-key")
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEBHOOK_INVALID_REQUEST"));
    }

    @Test
    void acceptsValidApiKeyWebhookAndAcknowledgesDuplicateTransfer() throws Exception {
        String body = """
                {"id":102,"gateway":"Vietcombank","transactionDate":"2026-12-10 10:00:00",
                 "accountNumber":"0123456789","code":"MM12345678","content":"MM12345678",
                 "transferType":"in","transferAmount":50000}
                """;

        mockMvc.perform(post("/api/v1/payment_transactions/webhook/sepay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, "Apikey test-api-key")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        doThrow(new DataIntegrityViolationException("duplicate key uq_provider_ref"))
                .when(paymentTransactionService).process(any());
        when(paymentTransactionService.alreadyReceived("SEPAY", "102")).thenReturn(true);

        mockMvc.perform(post("/api/v1/payment_transactions/webhook/sepay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, "Apikey test-api-key")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        assertThat(metrics.getDuplicateTransactionCount()).isEqualTo(1L);
    }

    @Test
    void nonDuplicateIntegrityViolationPropagatesErrorForGatewayRetryInsteadOfSilent200() throws Exception {
        String body = """
                {"id":103,"gateway":"Vietcombank","transactionDate":"2026-12-10 10:00:00",
                 "accountNumber":"0123456789","code":"MM12345678","content":"MM12345678",
                 "transferType":"in","transferAmount":50000}
                """;

        doThrow(new DataIntegrityViolationException("unexpected not-null failure"))
                .when(paymentTransactionService).process(any());
        when(paymentTransactionService.alreadyReceived("SEPAY", "103")).thenReturn(false);

        mockMvc.perform(post("/api/v1/payment_transactions/webhook/sepay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, "Apikey test-api-key")
                        .content(body))
                .andExpect(status().isConflict());
    }
}
