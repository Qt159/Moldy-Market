package com.moldy.moldymarket.payment.webhook;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.payment.dto.request.PaymentTransactionWebhookRequest;
import com.moldy.moldymarket.payment.webhook.sepay.SePayWebhookProvider;
import com.moldy.moldymarket.payment.webhook.sepay.SePayWebhookVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Comprehensive test suite for PAY-004: Null Gateway and Required Field Validation
 * Tests all required fields including gateway, accountNumber, transferAmount, etc.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("PAY-004: SePay Webhook Required Field Validation")
class SePayWebhookValidationTest {

    @Mock
    private SePayWebhookVerifier verifier;

    private ObjectMapper objectMapper;
    private SePayWebhookProvider provider;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        provider = new SePayWebhookProvider(verifier, objectMapper);
    }

    @Test
    @DisplayName("Should reject null gateway")
    void rejectNullGateway() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": null,
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("gateway is required");
    }

    @Test
    @DisplayName("Should reject empty gateway")
    void rejectEmptyGateway() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("gateway is required");
    }

    @Test
    @DisplayName("Should reject whitespace-only gateway")
    void rejectWhitespaceGateway() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "   ",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("gateway is required");
    }

    @Test
    @DisplayName("Should accept valid gateway")
    void acceptValidGateway() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000.00,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer MM12345678"
                }
                """;

        doNothing().when(verifier).verify(anyString(), any());

        IncomingTransfer transfer = provider.parse(payload);

        assertThat(transfer.gateway()).isEqualTo("MB");
        assertThat(transfer.provider()).isEqualTo("SEPAY");
    }

    @Test
    @DisplayName("Should reject missing transaction ID")
    void rejectMissingTransactionId() {
        String payload = """
                {
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("transaction id");
    }

    @Test
    @DisplayName("Should reject zero transaction ID")
    void rejectZeroTransactionId() {
        String payload = """
                {
                    "id": 0,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("non-positive");
    }

    @Test
    @DisplayName("Should reject missing account number")
    void rejectMissingAccountNumber() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("accountNumber is required");
    }

    @Test
    @DisplayName("Should reject null transfer amount")
    void rejectNullTransferAmount() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": null,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("transferAmount must be positive");
    }

    @Test
    @DisplayName("Should reject zero transfer amount")
    void rejectZeroTransferAmount() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 0,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("transferAmount must be positive");
    }

    @Test
    @DisplayName("Should reject negative transfer amount")
    void rejectNegativeTransferAmount() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": -100000,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("transferAmount must be positive");
    }

    @Test
    @DisplayName("Should reject transfer amount with more than 2 decimal places")
    void rejectInvalidAmountPrecision() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000.123,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("precision cannot exceed 2 decimal places");
    }

    @Test
    @DisplayName("Should reject missing transfer type")
    void rejectMissingTransferType() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("transferType is required");
    }

    @Test
    @DisplayName("Should reject invalid transfer type")
    void rejectInvalidTransferType() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "invalid",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("Unsupported transferType");
    }

    @Test
    @DisplayName("Should reject missing transaction date")
    void rejectMissingTransactionDate() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("transactionDate is required");
    }

    @Test
    @DisplayName("Should reject invalid transaction date format")
    void rejectInvalidDateFormat() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "transactionDate": "invalid-date",
                    "content": "Test transfer"
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("Invalid transactionDate format");
    }

    @Test
    @DisplayName("Should reject null content")
    void rejectNullContent() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": null
                }
                """;

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("content cannot be null");
    }

    @Test
    @DisplayName("Should accept empty string content")
    void acceptEmptyContent() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000.00,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": ""
                }
                """;

        doNothing().when(verifier).verify(anyString(), any());

        IncomingTransfer transfer = provider.parse(payload);

        assertThat(transfer.content()).isEmpty();
    }

    @Test
    @DisplayName("Should normalize optional fields to null when blank")
    void normalizeOptionalFieldsToNull() {
        String payload = """
                {
                    "id": 12345,
                    "gateway": "MB",
                    "accountNumber": "1234567890",
                    "subAccount": "   ",
                    "referenceCode": "",
                    "code": "  ",
                    "description": null,
                    "transferAmount": 100000.00,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test"
                }
                """;

        doNothing().when(verifier).verify(anyString(), any());

        IncomingTransfer transfer = provider.parse(payload);

        assertThat(transfer.subAccount()).isNull();
        assertThat(transfer.referenceCode()).isNull();
        assertThat(transfer.paymentCode()).isNull();
        assertThat(transfer.description()).isNull();
    }

    @Test
    @DisplayName("Should reject gateway exceeding maximum length")
    void rejectGatewayTooLong() {
        String longGateway = "A".repeat(101);
        String payload = String.format("""
                {
                    "id": 12345,
                    "gateway": "%s",
                    "accountNumber": "1234567890",
                    "transferAmount": 100000,
                    "transferType": "in",
                    "transactionDate": "2024-12-10 10:30:00",
                    "content": "Test"
                }
                """, longGateway);

        assertThatThrownBy(() -> provider.parse(payload))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("gateway exceeds maximum length");
    }
}
