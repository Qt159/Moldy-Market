# Detailed Design — Payment, SePay Webhook & `OrderFunds` Escrow

> *(Giữ tên file gốc `payment-escow.md` để tương thích tham chiếu; nội dung phản ánh mã nguồn `main` `2026-12-08`)*  
> **Nguồn code:** `PaymentService.java`, `PaymentTransactionService.java`, `SePayWebhookVerifier.java`, `PaymentCompletedEventListener.java`, `OrderFundsService.java`, `OrderFundsScheduler.java`, `EscrowService.java`.

---

## 1. Luồng Thanh toán Online (SePay) & COD

| Phương thức (`PaymentMethod`) | Cách tạo | Trạng thái ban đầu | Xác nhận tiền & Vào `OrderFunds` |
| :--- | :--- | :--- | :--- |
| **`ONLINE_BANKING`** | `CheckoutGroupService` → `PaymentService.createPayment` | `Payment`: `PENDING`, sinh `payment_code = MMxxxxxxxx` & `qr_bank_url` VietQR SePay (`sePay.bank.account`, `sePay.bank.name`), hạn 15 phút | `PaymentTransactionService` nhận SePay webhook `MATCHED` → phát `PaymentCompletedEvent` → `CheckoutPaymentService.confirmOnline` chuyển `Order -> CONFIRMED`, `Product -> SOLD`, gọi `orderFundsService.recordCollectedPayment(order)` tạo `OrderFunds(HELD)` |
| **`COD`** | `CheckoutGroupService` → `PaymentService.createPayment` | `Payment`: `PENDING` (không QR, không `expiredAt`), `CheckoutGroup`: `PAY_ON_DELIVERY`, `Order`: `PENDING_CONFIRMED` | Sau khi Seller `confirm` và Admin `start-shipping` → `mark-delivered`, Admin gọi `POST /api/v1/orders/admin/{orderId}/cod-collected` → gán `order.paidAt`, `Product -> SOLD`, gọi `orderFundsService.recordCollectedPayment(order)` tạo `OrderFunds(HELD)`; `AdminAuditEntry(ORDER_COD_COLLECT)` |

---

## 2. Xác thực & Đối soát Webhook SePay (`POST /api/v1/payment_transactions/webhook/{provider}`)

1. **Xác thực (`SePayWebhookVerifier`):**
   - Hỗ trợ **HMAC-SHA256**: Header `X-SePay-Signature: sha256=...` & `X-SePay-Timestamp` (sai số thời gian tối đa `±300s`, ký chuỗi `timestamp + "." + rawBody` bằng `sePay.webhook.secret-key`).
   - Hỗ trợ **API Key**: Header `Authorization: Apikey <key>` so sánh constant-time với `sePay.webhook.api-key`.
   - Thiếu hoặc sai cả hai → `401 PAYMENT_002` (`WEBHOOK_UNAUTHORIZED`).
2. **Idempotency & Match Logic (`PaymentTransactionService.process`):**
   - Lưu `payment_transactions` (unique `(provider, external_id)`). Giao dịch `TransferType.OUT` hoặc sai tài khoản nhận `sePay.bank.account` bị đánh dấu `IGNORED`.
   - Rút mã `MM[A-Z0-9]{8}` từ `paymentCode` / `content`. Không thấy → `UNMATCHED`.
   - Khóa `CheckoutGroup` → `Payment`. Nếu sai số tiền → `AMOUNT_MISMATCH`. Nếu `Payment` đã `SUCCESSFUL` → `DUPLICATE`. Nếu `CheckoutGroup` hết hạn → gọi `CheckoutExpirationService.expire` và ghi `LATE`.
   - Khớp hợp lệ → cập nhật `Payment(SUCCESSFUL, paidAt)`, `MatchStatus.MATCHED`, phát `PaymentCompletedEvent` (đồng bộ trong cùng transaction `PaymentCompletedEventListener` — lỗi rollback toàn bộ).

---

## 3. Vòng đời Ký quỹ `OrderFunds` vs `EscrowHold`

### 3.1 Ký quỹ đơn hàng sàn (`order_funds` + `OrderFundsService` + `OrderFundsScheduler`)
- **Ghi nhận (`HELD`):** Tạo lúc thanh toán Online thành công hoặc thu COD (`buyerPaidAmount = order.totalAmount`, `sellerPayoutAmount = order.totalAmount`).
- **Tự động giải ngân (`CAPTURED`):** Khi `Order` đạt `COMPLETED` (Buyer xác nhận hoặc `OrderCompletionScheduler` auto-complete sau 72h) và qua **`returnDeadline`** (+7 ngày), `OrderFundsScheduler` (chạy mỗi 60s) gọi `OrderFundsService.releaseIfDue`: chuyển `OrderFunds -> CAPTURED` và ghi có `WalletService.creditSellerPayout` (idempotency `"order-payout:" + orderId`).
- **Hoàn tiền tranh chấp (`REFUNDED`):** Khi Buyer mở tranh chấp (`DisputeStatus.OPEN`) và Admin duyệt `APPROVE`, `DisputeService` gọi `OrderFundsService.refundDisputedOrder`: chuyển `OrderFunds -> REFUNDED`, ghi có ví Buyer (`WalletService.creditDisputeRefund`, idempotency `"dispute-refund:" + orderId`), và chuyển `Order -> REFUNDED`.

### 3.2 `EscrowHold` & `/api/v1/escrows/**` (`EscrowController`)
- `EscrowController` (`/hold`, `/orders/{orderId}/capture`, `/orders/{orderId}/release`) được bảo vệ bởi `@PreAuthorize("hasAuthority('ADMIN_PORTAL_ACCESS')")`.
- `EscrowService` chủ động chặn xung đột dữ liệu với `order_funds`: không cho tạo/capture/release `EscrowHold` trên các đơn marketplace đã có dòng `order_funds` (`INVALID_ESCROW_STATE`).
