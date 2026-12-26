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
- Nếu người nhận có thông tin ngân hàng, khoản tiền chuyển sang `PENDING_BANK_TRANSFER`. Khi Admin đã nhận xử lý xác nhận chuyển khoản kèm minh chứng, trạng thái chuyển sang `BANK_TRANSFER_COMPLETED` và số dư chờ giải ngân giảm tương ứng. Ví không được cộng lần nữa.
- Nếu người nhận chưa có thông tin ngân hàng, khoản tiền chuyển sang `CAPTURED` và ví được cộng `sellerPayoutAmount` vào `availableBalance` với loại giao dịch `CAPTURE`. Khoản 0 đồng được tất toán trực tiếp.
- Nếu Buyer khiếu nại và Admin `APPROVE`, `OrderFundsService.refundDisputedOrder` chuyển `HELD → REFUNDED` và cộng `buyerPaidAmount` vào ví Buyer (`TransactionType.REFUND`).

Khi đơn đã thanh toán quá hạn xác nhận của bên bán, hệ thống kiểm tra giao dịch và khoản giữ của riêng đơn đó trước khi hoàn vào ví người mua. Thanh toán chung của checkout vẫn được giữ để đối soát. Đơn COD chưa thu tiền chỉ được giải phóng giữ chỗ và cập nhật số tiền còn phải thu.

#### Tài khoản nhận tiền của shop không hợp lệ

Admin đã nhận xử lý gửi `POST /api/v1/admin/orders/{orderId}/settlement/invalid-account` với `reason` dài 5–255 ký tự sau khi loại khoảng trắng đầu cuối và `confirmedNotTransferred=true`. Server khóa đơn và khoản quyết toán theo cùng thứ tự với luồng hoàn tất chuyển khoản. Server xác định chủ shop từ gian hàng và số tiền từ `sellerPayoutAmount`. Client không chọn ví hoặc số tiền.

Khi thành công, `PENDING_BANK_TRANSFER` chuyển thành `BANK_ACCOUNT_INVALID`, tiền được cộng vào `availableBalance` của chủ shop và rời `pendingSettlementBalance`. Trạng thái này kết thúc lệnh và được tính vào tổng đã trả qua ví. Giao dịch có khóa `order-payout:{orderId}`. Nếu không ghi nhận được khoản cộng, giao dịch cơ sở dữ liệu bị hủy để đối soát. Lý do và người nhận được lưu trên khoản quyết toán, thông báo trong ứng dụng dẫn chủ shop đến ví để cập nhật ngân hàng hoặc tạo lệnh rút. Liên kết ngân hàng hiện tại không tự thay đổi.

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
    PROCESSING --> PROCESSING: Admin POST /admin/{id}/claim
    PROCESSING --> COMPLETED: Admin phụ trách PATCH /{id}/complete (trừ pending_withdraw_balance)
    PROCESSING --> FAILED: Admin phụ trách PATCH /{id}/fail (hoàn available_balance)
```

Cả giải ngân đơn hàng và rút ví đều lưu người nhận và thời điểm nhận xử lý ngay trên bản ghi, dưới khóa ghi của PostgreSQL. Nhận lại cùng một lệnh bằng cùng tài khoản giữ nguyên thời điểm ban đầu. Admin khác không thể nhận, đọc số tài khoản đầy đủ hoặc xác nhận lệnh đó. Xem [quy trình xử lý lỗi sau khi chuyển](../deployment/security-audit-rollout.md). Hệ thống không kiểm soát thao tác lặp ngoài ứng dụng ngân hàng.

### Điểm cứng bảo mật đã hoàn thiện (`20261206-withdrawal-hardening.sql` & `c252aaa`)
- **Controller RBAC:** `GET /me` (`WALLET_VIEW`), `POST /` & `POST /{id}/cancel` (`WALLET_WITHDRAW`), các endpoint `/admin`, `/{id}/approve`, `/{id}/complete`, `/{id}/reject`, `/{id}/fail` đều yêu cầu `ADMIN_PORTAL_ACCESS`.
- **Idempotency & Chống Race Condition:** Khóa ví (`findByUserIdForUpdate`), ràng buộc duy nhất `uq_withdrawal_wallet_idempotency(wallet_id, idempotency_key)` trên mỗi ví, và trường `@Version` trên `Withdrawal`.
- **Chuyển khoản thủ công mặc định:** `wallet.withdrawal.auto-approval.enabled` mặc định là `false` và `PayoutService` chế độ manual, Admin xác nhận chuyển khoản thật rồi chuyển sang `COMPLETED`.
