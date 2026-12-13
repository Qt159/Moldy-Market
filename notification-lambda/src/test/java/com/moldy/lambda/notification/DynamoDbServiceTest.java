package com.moldy.lambda.notification;

import com.moldy.shared.notification.NotificationEvent;
import com.moldy.shared.notification.NotificationType;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DynamoDbServiceTest {
    private final DynamoDbClient client = mock(DynamoDbClient.class);
    private final DynamoDbService service = new DynamoDbService(client, "notification-delivery");

    @Test
    void notificationRecordUsesEventIdAndIsIdempotent() {
        when(client.putItem(any(PutItemRequest.class))).thenThrow(
                ConditionalCheckFailedException.builder().message("duplicate").build());

        assertThat(service.saveNotificationIfAbsent(event())).isFalse();
        verify(client).putItem(any(PutItemRequest.class));
    }

    @Test
    void completedDuplicateIsAcknowledged() {
        when(client.updateItem(any(UpdateItemRequest.class)))
                .thenThrow(ConditionalCheckFailedException.builder().message("already complete").build());
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder()
                .item(Map.of("deliveryStatus", AttributeValue.fromS("SENT"))).build());

        assertThat(service.claimDelivery(event(), "EMAIL")).isNull();
        verify(client).getItem(any(GetItemRequest.class));
    }

    @Test
    void activeClaimIsRetriedInsteadOfAcknowledged() {
        when(client.updateItem(any(UpdateItemRequest.class)))
                .thenThrow(ConditionalCheckFailedException.builder().message("lease active").build());
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder()
                .item(Map.of("deliveryStatus", AttributeValue.fromS("SENDING"))).build());

        assertThatThrownBy(() -> service.claimDelivery(event(), "EMAIL"))
                .isInstanceOf(RetryableException.class);
    }

    @Test
    void dynamoClaimFailureIsRetried() {
        when(client.updateItem(any(UpdateItemRequest.class)))
                .thenThrow(DynamoDbException.builder().message("service unavailable").build());

        assertThatThrownBy(() -> service.claimDelivery(event(), "EMAIL"))
                .isInstanceOf(RetryableException.class);
    }

    @Test
    void statusLookupFailureIsRetried() {
        when(client.updateItem(any(UpdateItemRequest.class)))
                .thenThrow(ConditionalCheckFailedException.builder().message("claim conflict").build());
        when(client.getItem(any(GetItemRequest.class)))
                .thenThrow(DynamoDbException.builder().message("service unavailable").build());

        assertThatThrownBy(() -> service.claimDelivery(event(), "EMAIL"))
                .isInstanceOf(RetryableException.class);
    }

    @Test
    void usesEventIdentityAndDocumentedStringKeys() {
        when(client.updateItem(any(UpdateItemRequest.class))).thenReturn(
                software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse.builder().build());

        service.claimDelivery(event(), "EMAIL");

        var request = org.mockito.ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(client).updateItem(request.capture());
        assertThat(request.getValue().key()).containsEntry("PK", AttributeValue.fromS("EVENT#"
                + event().eventId()));
        assertThat(request.getValue().key()).containsEntry("SK", AttributeValue.fromS("EMAIL"));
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
}
