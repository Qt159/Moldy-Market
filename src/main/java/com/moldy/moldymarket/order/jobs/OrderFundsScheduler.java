package com.moldy.moldymarket.order.jobs;

import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.order.service.OrderFundsService;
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
@ConditionalOnProperty(name = "order-funds.settlement.enabled", havingValue = "true", matchIfMissing = true)
public class OrderFundsScheduler {
    private final OrderFundsRepository fundsRepository;
    private final OrderFundsService fundsService;

    @Scheduled(fixedDelayString = "${order-funds.settlement.interval-ms:60000}")
    public void releaseMatureFunds() {
        Instant cutoff = Instant.now();
        for (UUID orderId : fundsRepository.findDueOrderIds(
                OrderStatus.COMPLETED, OrderFunds.State.HELD, cutoff)) {
            try {
                fundsService.releaseIfDue(orderId, cutoff);
            } catch (RuntimeException error) {
                log.error("Failed to settle funds for order {}", orderId, error);
            }
        }
    }
}
