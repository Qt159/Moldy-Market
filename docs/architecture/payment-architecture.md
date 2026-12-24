# Kiến trúc Payment Module

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`PaymentController`, `PaymentTransactionController`, `PaymentService`, `PaymentTransactionService`, `SePayWebhookVerifier`)

---

## 1. Tổng quan

Module `payment` đảm nhiệm sinh giao dịch thanh toán theo phiên `CheckoutGroup`, tạo mã chuyển khoản VietQR cho **SePay**, và tiếp nhận / xác thực / đối soát webhook biến động số dư ngân hàng từ SePay cũng như hỗ trợ phương thức **COD**.

### Phân định ranh giới với các module khác

| Module | Trách nhiệm thực tế trong code |
| :--- | :--- |
| **`payment`** | Lưu `Payment` (1-1 với `CheckoutGroup`), tạo QR (`payment_code` dạng `MMxxxxxxxx`), nhận webhook tại `PaymentTransactionController`, lưu nhật ký `PaymentTransaction` (`raw_payload`), phát `PaymentCompletedEvent`. |
| **`order`** | `CheckoutGroupService` gọi `paymentService.createPayment(...)`; `PaymentCompletedEventListener` gọi `CheckoutPaymentService.confirmOnline(...)`; `OrderFundsService` ghi nhận tiền `HELD` và giải ngân/hoàn tiền. |
| **`wallet`** | Sổ cái `Wallet`, `WalletTransaction`, lệnh rút tiền `Withdrawal`, và `EscrowHold`. |
| **`dispute`** | Xử lý khiếu nại và kích hoạt `OrderFundsService.refundDisputedOrder(...)`. |

---

## 2. Cơ chế SePay Webhook & Idempotency

- Endpoint công khai: `POST /api/v1/payment_transactions/webhook/{provider}` (trả JSON thô không bọc `ApiResponse`).
- **Xác thực kép (`SePayWebhookVerifier`):**
  1. `X-SePay-Signature` + `X-SePay-Timestamp` (`HMAC-SHA256` trên `ts + "." + rawBody`, cửa sổ lệch tối đa `±300s`).
  2. `Authorization: Apikey <key>` (đối chiếu với `sePay.webhook.api-key`).
- **Chống xử lý trùng & Đối soát (`PaymentTransactionService`):**
  - Ràng buộc DB `uq_provider_ref(provider, external_id)` trên bảng `payment_transactions`.
  - Lọc `TransferType.IN` và đúng số tài khoản nhận `sePay.bank.account`.
  - Trích xuất mã `MM[A-Z0-9]{8}`, khóa `CheckoutGroup` → `Payment` theo đúng thứ tự lock tránh deadlock, kiểm tra khớp số tiền (`AMOUNT_MISMATCH`), trạng thái (`DUPLICATE`, `LATE`), và cập nhật đồng bộ đơn + giỏ hàng + `OrderFunds` qua `PaymentCompletedEvent`.
