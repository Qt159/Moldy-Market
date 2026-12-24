package com.moldy.moldymarket.payment.webhook;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.payment.enums.TransferType;
import com.moldy.moldymarket.payment.webhook.sepay.SePayWebhookProvider;
import com.moldy.moldymarket.payment.webhook.sepay.SePayWebhookVerifier;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SePayWebhookProviderTest {

    private final SePayWebhookProvider provider =
            new SePayWebhookProvider(new SePayWebhookVerifier(null, com.moldy.moldymarket.payment.observability.PaymentMetrics.noop()), new ObjectMapper());

    @Test
    void parsesValidIncomingWebhook() {
        String json = """
                {
                  "id": 98765,
                  "gateway": "Vietcombank",
                  "transactionDate": "2026-12-10 14:30:00",
                  "accountNumber": " 0123456789 ",
                  "subAccount": " VA999 ",
                  "code": "MM12345678",
                  "content": "Thanh toan MM12345678",
                  "transferType": "in",
                  "transferAmount": 150000,
                  "referenceCode": "FT2634499911",
                  "description": "Chuyen khoan"
                }
                """;

        IncomingTransfer parsed = provider.parse(json);

        assertThat(parsed.provider()).isEqualTo("SEPAY");
        assertThat(parsed.externalId()).isEqualTo("98765");
        assertThat(parsed.gateway()).isEqualTo("Vietcombank");
        assertThat(parsed.accountNumber()).isEqualTo("0123456789");
        assertThat(parsed.subAccount()).isEqualTo("VA999");
        assertThat(parsed.type()).isEqualTo(TransferType.IN);
        assertThat(parsed.amount()).isEqualByComparingTo(new BigDecimal("150000"));
        assertThat(parsed.paymentCode()).isEqualTo("MM12345678");
    }

    @Test
    void rejectsNullOrEmptyGatewayInsteadOfUsingDefault() {
        String nullGateway = """
                {"id":1,"transactionDate":"2026-12-10 14:30:00","accountNumber":"0123456789",
                 "content":"MM12345678","transferType":"in","transferAmount":10000}
                """;
        String blankGateway = """
                {"id":1,"gateway":"   ","transactionDate":"2026-12-10 14:30:00","accountNumber":"0123456789",
                 "content":"MM12345678","transferType":"in","transferAmount":10000}
                """;

        assertInvalidPayload(nullGateway);
        assertInvalidPayload(blankGateway);
    }

    @Test
    void rejectsMissingOrInvalidTransactionId() {
        assertInvalidPayload("""
                {"gateway":"VCB","transactionDate":"2026-12-10 14:30:00","accountNumber":"0123456789",
                 "content":"MM12345678","transferType":"in","transferAmount":10000}
                """);
        assertInvalidPayload("""
                {"id":0,"gateway":"VCB","transactionDate":"2026-12-10 14:30:00","accountNumber":"0123456789",
                 "content":"MM12345678","transferType":"in","transferAmount":10000}
                """);
    }

    @Test
    void rejectsMissingAccountNumberOrInvalidAmount() {
        assertInvalidPayload("""
                {"id":1,"gateway":"VCB","transactionDate":"2026-12-10 14:30:00","accountNumber":" ",
                 "content":"MM12345678","transferType":"in","transferAmount":10000}
                """);
        assertInvalidPayload("""
                {"id":1,"gateway":"VCB","transactionDate":"2026-12-10 14:30:00","accountNumber":"0123456789",
                 "content":"MM12345678","transferType":"in","transferAmount":0}
                """);
        assertInvalidPayload("""
                {"id":1,"gateway":"VCB","transactionDate":"2026-12-10 14:30:00","accountNumber":"0123456789",
                 "content":"MM12345678","transferType":"in","transferAmount":-500}
                """);
    }

    @Test
    void rejectsInvalidTransferDirectionInsteadOfCoercingToOut() {
        assertInvalidPayload("""
                {"id":1,"gateway":"VCB","transactionDate":"2026-12-10 14:30:00","accountNumber":"0123456789",
                 "content":"MM12345678","transferType":"refund","transferAmount":10000}
                """);
        assertInvalidPayload("""
                {"id":1,"gateway":"VCB","transactionDate":"2026-12-10 14:30:00","accountNumber":"0123456789",
                 "content":"MM12345678","transferAmount":10000}
                """);
    }

    @Test
    void rejectsInvalidTimestampAndAllowsContentWithoutPaymentCodeForReconciliation() {
        assertInvalidPayload("""
                {"id":1,"gateway":"VCB","transactionDate":"not-a-timestamp","accountNumber":"0123456789",
                 "content":"MM12345678","transferType":"in","transferAmount":10000}
                """);

        IncomingTransfer noRef = provider.parse("""
                {"id":2,"gateway":"VCB","transactionDate":"2026-12-10 14:30:00","accountNumber":"0123456789",
                 "content":"Khach chuyen tien khong ghi ma","transferType":"in","transferAmount":10000}
                """);
        assertThat(noRef.content()).isEqualTo("Khach chuyen tien khong ghi ma");
        assertThat(noRef.paymentCode()).isNull();
    }

    private void assertInvalidPayload(String body) {
        assertThatThrownBy(() -> provider.parse(body))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.WEBHOOK_INVALID_REQUEST);
    }
}
