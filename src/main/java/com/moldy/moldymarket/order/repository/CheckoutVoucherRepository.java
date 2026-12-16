package com.moldy.moldymarket.order.repository;

import com.moldy.moldymarket.order.entity.CheckoutVoucher;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CheckoutVoucherRepository extends JpaRepository<CheckoutVoucher, UUID> {
    List<CheckoutVoucher> findAllByCheckoutGroupId(UUID checkoutGroupId);
    boolean existsByCheckoutGroupIdAndVoucherId(UUID checkoutGroupId, UUID voucherId);
}
