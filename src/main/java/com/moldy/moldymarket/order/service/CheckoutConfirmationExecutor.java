package com.moldy.moldymarket.order.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

// Xác nhận checkout trong transaction riêng, tránh rollback trạng thái payment thành công.
@Service
@RequiredArgsConstructor
public class CheckoutConfirmationExecutor {

    private final CheckoutPaymentService checkoutPaymentService;

    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 15)
    public void confirmOnline(UUID checkoutId) {
        checkoutPaymentService.confirmOnline(checkoutId);
    }
}
