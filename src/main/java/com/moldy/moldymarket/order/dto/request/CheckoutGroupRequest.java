package com.moldy.moldymarket.order.dto.request;

import com.moldy.moldymarket.payment.enums.PaymentMethod;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.List;
import java.util.UUID;

// Voucher fields: hỗ trợ tối đa một Platform Voucher và một Store Voucher.
public record CheckoutGroupRequest(
        @NotEmpty @Size(max = 20)
        List<@Valid OrderItemRequest> orderItems,
        @NotBlank @Size(max = 255)
        String receiverName,
        @NotBlank @Pattern(regexp = "^(\\+84|0)\\d{9,10}$", message = "Invalid Vietnamese phone nunmber")
        String phoneNumber,
        @NotBlank @Size(max = 500)
        String shippingAddress,
        @NotNull
        PaymentMethod method,
        @Size(max = 500)
        String note,
        @Size(max = 50)
        String platformVoucherCode,
        @Size(max = 50)
        String storeVoucherCode) {

            // ko dùng voucher
    public CheckoutGroupRequest(
            List<OrderItemRequest> orderItems, String receiverName, String phoneNumber,
            String shippingAddress, PaymentMethod method, String note) {
        this(orderItems, receiverName, phoneNumber, shippingAddress, method, note, null, null);
    }

    // dùng store voucher, không có platform voucher
    public CheckoutGroupRequest(
            List<OrderItemRequest> orderItems, String receiverName, String phoneNumber,
            String shippingAddress, PaymentMethod method, String platformVoucherCode,
            String storeVoucherCode) {
        this(orderItems, receiverName, phoneNumber, shippingAddress, method, null,
                platformVoucherCode, storeVoucherCode);
    }
}
