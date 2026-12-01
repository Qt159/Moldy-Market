package com.moldy.lambda.notification;

import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.moldy.shared.notification.NotificationEvent;
import com.moldy.shared.notification.NotificationType;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationHandlerTest {
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final DynamoDbService dynamo = mock(DynamoDbService.class);
    private final BrevoEmailService email = mock(BrevoEmailService.class);
    private NotificationHandler handler;

    @BeforeEach
    void setUp() {
        handler = new NotificationHandler(mapper, dynamo, email);
    }

    @Test
    void sendsValidVersionedEmailAndMarksTheClaimSent() throws Exception {
        NotificationEvent event = event();
        when(dynamo.claimDelivery(event, "EMAIL")).thenReturn("claim-1");

        var response = handler.handleRequest(batch(message("m-1", mapper.writeValueAsString(event))), null);

        assertThat(response.getBatchItemFailures()).isEmpty();
        verify(email).sendEmail(event);
        verify(dynamo).markDeliverySent(event, "EMAIL", "claim-1");
    }

    @Test
    void partialBatchResponseIncludesOnlyMalformedMessage() throws Exception {
        NotificationEvent event = event();
        when(dynamo.claimDelivery(event, "EMAIL")).thenReturn(null);

        var response = handler.handleRequest(batch(
                message("valid", mapper.writeValueAsString(event)),
                message("invalid", "not-json")), null);

        assertThat(response.getBatchItemFailures().stream()
                .map(SQSBatchResponse.BatchItemFailure::getItemIdentifier).toList())
                .containsExactly("invalid");
        verify(email, never()).sendEmail(event);
    }

    @Test
    void malformedPayloadIsNotAcknowledged() {
        var response = handler.handleRequest(batch(message("bad", "{}")), null);
        assertThat(response.getBatchItemFailures().stream()
                .map(SQSBatchResponse.BatchItemFailure::getItemIdentifier).toList())
                .containsExactly("bad");
    }

    private NotificationEvent event() {
        return new NotificationEvent(1,
                "11111111-1111-1111-1111-111111111111", "PaymentCompleted",
                "22222222-2222-2222-2222-222222222222", "PAYMENT",
                "33333333-3333-3333-3333-333333333333",
                "44444444-4444-4444-4444-444444444444", NotificationType.PAYMENT_SUCCEEDED,
                "PAYMENT", "33333333-3333-3333-3333-333333333333",
                "Payment complete", "Your payment completed.", Instant.parse("2026-01-01T00:00:00Z"),
                "buyer@example.test", true);
    }

    private static SQSEvent batch(SQSEvent.SQSMessage... messages) {
        SQSEvent event = new SQSEvent();
        event.setRecords(List.of(messages));
        return event;
    }

    private static SQSEvent.SQSMessage message(String id, String body) {
        SQSEvent.SQSMessage message = new SQSEvent.SQSMessage();
        message.setMessageId(id);
        message.setBody(body);
        return message;
    }
}
