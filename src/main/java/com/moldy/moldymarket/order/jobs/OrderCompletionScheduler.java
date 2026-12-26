package com.moldy.moldymarket.order.jobs;

import com.moldy.moldymarket.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "order.completion.enabled", havingValue = "true", matchIfMissing = true)
public class OrderCompletionScheduler {
    private final OrderService orderService;

    @Scheduled(fixedDelayString = "${order.confirmation.interval-ms:60000}")
    public void expireUnconfirmedOrders() {
        Instant now = Instant.now();
        for (UUID orderId : orderService.findExpiredConfirmations(now)) {
            try {
                orderService.expireSellerConfirmation(orderId, now);
            } catch (RuntimeException error) {
                log.error("Failed to expire seller confirmation for order {}", orderId, error);
            }
        }
    }

    @Scheduled(fixedDelayString = "${order.completion.interval-ms:60000}")
    public void completeDueOrders() {
        Instant now = Instant.now();
        for (UUID orderId : orderService.findOrdersDueForAutomaticCompletion(now)) {
            try {
                orderService.autoCompleteDeliveredOrder(orderId, now);
            } catch (RuntimeException error) {
                log.error("Failed to complete delivered order {}", orderId, error);
            }
        }
    }
}
