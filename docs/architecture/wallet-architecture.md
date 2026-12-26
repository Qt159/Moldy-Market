# MoldyMarket — Tài liệu Kiến trúc Module Wallet & Escrow (`wallet` + `order_funds`)

> Mục 1 và 2 mô tả cách tính số dư và giải ngân trên nhánh `feature/settlement`.

---

## 1. Tổng quan & Mô hình số dư

Mỗi cá nhân có ví riêng. Hai API `GET /api/v1/wallets/me` và `GET /api/v1/wallets/{userId}/balance` trả các trường sau trong `data`.

| Trường | Ý nghĩa | Nguồn |
|---|---|---|
| `availableBalance` | Số dư có thể rút | `wallet.available_balance` |
| `heldBalance` | Tiền bán hàng đang giữ | Tổng `seller_payout_amount` của các khoản `HELD` |
| `pendingSettlementBalance` | Tiền bán hàng đang chờ chuyển khoản | Tổng `seller_payout_amount` của các khoản `PENDING_BANK_TRANSFER` |
| `pendingWithdrawBalance` | Tiền đã yêu cầu rút từ ví | `wallet.pending_withdraw_balance` |

Hai số dư tính từ `order_funds` trả về 0 khi không có khoản phù hợp. Đơn của shop thuộc về chủ shop, kể cả khi nhân viên đăng sản phẩm hoặc xử lý đơn. Nếu không xác định được chủ shop, hệ thống dừng giải ngân để đối soát. Đơn cá nhân có `storeId` trống thuộc về người bán. Hệ thống không tự chia tiền bán hàng hoặc trả lương cho nhân viên.

Mỗi người dùng được tự động khởi tạo ví khi đăng ký (`AuthenticationService.register`) hoặc lazy-init an toàn (`WalletService.getOrCreateWallet`). Mọi biến động số dư đều ghi vào bảng append-only `wallet_transaction` với `idempotency_key` duy nhất (ví dụ `"order-payout:" + orderId`, `"dispute-refund:" + orderId`, `"wd-hold:" + id`).

---

## 2. Hai cơ chế Ký quỹ đang tồn tại song song

### 2.1 Sổ tiền đơn hàng tự động (`order_funds` — Luồng Marketplace chính)
Được bổ sung qua `deploy/sql/20261206-order-funds.sql`:
- Khi thanh toán Online thành công (`CheckoutPaymentService`) hoặc Admin thu COD (`OrderService`), `OrderFundsService.recordCollectedPayment` tạo bản ghi `order_funds` (`HELD`).
- Khi đơn đã `COMPLETED` và đến `returnDeadline`, `OrderFundsScheduler` kiểm tra các khoản đang giữ. Khoảng nghỉ mặc định giữa hai lượt kiểm tra là 60 giây.
- Nếu người nhận có thông tin ngân hàng, khoản tiền chuyển sang `PENDING_BANK_TRANSFER`. Khi Admin xác nhận chuyển khoản kèm minh chứng, trạng thái chuyển sang `BANK_TRANSFER_COMPLETED` và số dư chờ giải ngân giảm tương ứng. Ví không được cộng lần nữa.
- Nếu người nhận chưa có thông tin ngân hàng, khoản tiền chuyển sang `CAPTURED` và ví được cộng `sellerPayoutAmount` vào `availableBalance` với loại giao dịch `CAPTURE`. Khoản 0 đồng được tất toán trực tiếp.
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
