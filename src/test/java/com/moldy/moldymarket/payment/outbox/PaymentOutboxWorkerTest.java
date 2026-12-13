package com.moldy.moldymarket.payment.outbox;

import com.moldy.moldymarket.payment.entity.PaymentOutboxEvent.EventType;
import com.moldy.moldymarket.payment.observability.PaymentMetrics;
import com.moldy.moldymarket.payment.outbox.PaymentOutboxRepository.ClaimedPaymentOutboxEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentOutboxWorkerTest {
    @Mock PaymentOutboxRepository outboxRepository;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock ObjectMapper objectMapper;

    PaymentMetrics metrics;
    PaymentOutboxWorker worker;

    @BeforeEach
    void setUp() {
        metrics = PaymentMetrics.noop();
        worker = new PaymentOutboxWorker(outboxRepository, metrics, eventPublisher, objectMapper,
                20, 5, Duration.ofSeconds(5), Duration.ofMinutes(5), Duration.ofMinutes(2));
    }

    @Test
    void paymentSucceededEventIsMarkedCompletedWithoutCallingProcessingService() {
        UUID checkoutId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID token = UUID.randomUUID();
        ClaimedPaymentOutboxEvent event = new ClaimedPaymentOutboxEvent(
                eventId, "PAYMENT_SUCCEEDED:" + checkoutId, EventType.PAYMENT_SUCCEEDED,
                checkoutId, "{}", 0, token);
        when(outboxRepository.claimBatch(eq(20), eq(Duration.ofMinutes(2)), any())).thenReturn(List.of(event));

        worker.processPendingEvents();

        verify(outboxRepository).markCompleted(eventId, token);
        verifyNoMoreInteractions(outboxRepository);
    }

    @Test
    void exponentialBackoffCalculation() {
        assertThat(worker.retryDelay(0)).isEqualTo(Duration.ofSeconds(5));
        assertThat(worker.retryDelay(1)).isEqualTo(Duration.ofSeconds(10));
        assertThat(worker.retryDelay(2)).isEqualTo(Duration.ofSeconds(20));
        assertThat(worker.retryDelay(100)).isEqualTo(Duration.ofMinutes(5));
    }
}
