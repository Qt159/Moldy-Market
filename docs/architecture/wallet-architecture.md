# MoldyMarket — Tài liệu Kiến trúc Module Wallet & Escrow (`wallet` + `order_funds`)

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`WalletController`, `WithdrawalController`, `EscrowController`, `WalletService`, `WithdrawalService`, `EscrowService`, `OrderFundsService`, `OrderFundsScheduler`)

---

## 1. Tổng quan & Mô hình số dư

Module `wallet` vận hành **Sổ cái nội bộ (`Wallet`, `WalletTransaction`, `Withdrawal`, `EscrowHold`)** cho người bán, thẩm định viên và người mua được hoàn tiền:

1. **`available_balance`:** Số dư khả dụng (rút được về tài khoản ngân hàng).
2. **`held_balance`:** Số dư đang bị tạm giữ bởi `EscrowHold`.
3. **`pending_withdraw_balance`:** Số dư đang chờ duyệt/xử lý rút tiền (`WithdrawalStatus.REQUESTED` / `PROCESSING`).

Mỗi người dùng được tự động khởi tạo ví khi đăng ký (`AuthenticationService.register`) hoặc lazy-init an toàn (`WalletService.getOrCreateWallet`). Mọi biến động số dư đều ghi vào bảng append-only `wallet_transaction` với `idempotency_key` duy nhất (ví dụ `"order-payout:" + orderId`, `"dispute-refund:" + orderId`, `"wd-hold:" + id`).

---

## 2. Hai cơ chế Ký quỹ đang tồn tại song song

### 2.1 Sổ tiền đơn hàng tự động (`order_funds` — Luồng Marketplace chính)
Được bổ sung qua `deploy/sql/20261206-order-funds.sql`:
- Khi thanh toán Online thành công (`CheckoutPaymentService`) hoặc Admin thu COD (`OrderService`), `OrderFundsService.recordCollectedPayment` tạo bản ghi `order_funds` (`HELD`).
- Sau khi `Order` hoàn tất (`COMPLETED`) và qua hạn đổi trả **7 ngày** (`returnDeadline`), `OrderFundsScheduler` (60s) tự động chuyển `HELD → CAPTURED` và cộng `sellerPayoutAmount` vào `Wallet.availableBalance` (`TransactionType.RELEASE`).
- Nếu Buyer khiếu nại và Admin `APPROVE`, `OrderFundsService.refundDisputedOrder` chuyển `HELD → REFUNDED` và cộng `buyerPaidAmount` vào ví Buyer (`TransactionType.REFUND`).

### 2.2 Bảng `escrow_holds` & `EscrowController` (`/api/v1/escrows`)
- Toàn bộ 3 endpoint `/hold`, `/orders/{orderId}/capture`, `/orders/{orderId}/release` được bảo vệ bằng `@PreAuthorize("hasAuthority('ADMIN_PORTAL_ACCESS')")`.
- `EscrowService` chủ động từ chối tạo/capture/release `EscrowHold` nếu `orderId` là đơn marketplace đã có dữ liệu trong `order_funds` (`INVALID_ESCROW_STATE`), đảm bảo không xảy ra giải ngân kép.

---

## 3. Quy trình & Bảo mật Rút tiền (`WithdrawalController` / `WithdrawalService`)

```mermaid
stateDiagram-v2
    [*] --> REQUESTED: Buyer/Seller/Appraiser POST /api/v1/withdrawals
    REQUESTED --> CANCELLED: Chủ ví POST /{id}/cancel (hoàn available_balance)
    REQUESTED --> PROCESSING: Admin PATCH /{id}/approve
    REQUESTED --> REJECTED: Admin PATCH /{id}/reject (hoàn available_balance)
    PROCESSING --> COMPLETED: Admin PATCH /{id}/complete (trừ pending_withdraw_balance)
    PROCESSING --> FAILED: Admin PATCH /{id}/fail (hoàn available_balance)
```

### Điểm cứng bảo mật đã hoàn thiện (`20261206-withdrawal-hardening.sql` & `c252aaa`)
- **Controller RBAC:** `GET /me` (`WALLET_VIEW`), `POST /` & `POST /{id}/cancel` (`WALLET_WITHDRAW`), các endpoint `/admin`, `/{id}/approve`, `/{id}/complete`, `/{id}/reject`, `/{id}/fail` đều yêu cầu `ADMIN_PORTAL_ACCESS`.
- **Idempotency & Chống Race Condition:** Khóa ví (`findByUserIdForUpdate`), ràng buộc duy nhất `uq_withdrawal_wallet_idempotency(wallet_id, idempotency_key)` trên mỗi ví, và trường `@Version` trên `Withdrawal`.
- **Chuyển khoản thủ công mặc định:** `wallet.withdrawal.auto-approval.enabled` mặc định là `false` và `PayoutService` chế độ manual, Admin xác nhận chuyển khoản thật rồi chuyển sang `COMPLETED`.
