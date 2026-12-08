# Báo Cáo Kiểm Toán Bảo Mật Pre-Production — Moldy Market (Full-Stack)

> [!IMPORTANT]
> **Kết luận Go-Live: CHƯA SẴN SÀNG LÊN PRODUCTION (NO-GO).**  
> Hệ thống có nền tảng bảo mật cơ bản tốt (JWT HS256 ≥32B, chống SQLi ở Search, chống CSV Formula Injection, kiểm soát STOMP channel participant), nhưng tồn tại **4 lỗi CRITICAL (P0)** và **10 lỗi HIGH (P1)** liên quan trực tiếp đến **thu hồi phiên đăng nhập (Refresh Token)**, **đối soát tiền ví/Escrow/Dispute**, **CORS cookie & Reverse-Proxy Rate Limit**, **S3 upload abuse**, **XSS qua URL scheme**, và **cấu hình profile production mặc định**.

---

## 1. Kiến trúc Quét Orchestrator 2 Model

| Vai trò | Model | Phạm vi kiểm toán |
|---|---|---|
| **Worker Model A** | **Gemini 4 Carbon (High)** | Backend Auth/JWT, Refresh Token, RBAC, Spring Security, CORS/CSRF, Rate Limit, WebSocket/STOMP, S3 Storage, Secrets/YAML/Docker/Lambda |
| **Worker Model B** | **Gemini 4 Hydrogen (High)** | (1) Backend Financial & Business Logic (Payment, SePay, Wallet, Escrow, Withdrawal, Order, Voucher, Offer, Dispute, Appraisal, 43 Controllers); (2) User Frontend & Admin Frontend + Đối chiếu API Contract |
| **Coordinator & Cross-Verifier** | **Gemini 4 Neon (High)** | Đối chiếu chéo (cross-verify) trực tiếp trên mã nguồn cho các lỗ hổng Critical/High, loại bỏ false positive, hợp nhất & phân loại mức độ |

> [!NOTE]
> Ban đầu orchestrator khởi chạy `Claude Opus 5.5 (High)` cùng `Gemini 4`, nhưng `Claude Opus 5.5` bị chặn bởi bộ lọc phía provider ngay khi khởi tạo worker; orchestrator đã tự động chuyển sang cặp 2 model độc lập **Gemini 4 Carbon (High)** + **Gemini 4 Hydrogen (High)** chạy song song toàn diện trên cả 3 repo (`c:\Do An Tot Nghiep`, `Moldy-Market-User-Frontend`, `Moldy-Market-Admin-Frontend`).

### Thống kê tổng hợp lỗ hổng (đã khử trùng lặp & xác minh trực tiếp trong mã nguồn)

| Mức độ | Backend (Auth/Infra/Realtime) | Backend (Tài chính/Nghiệp vụ) | Frontend (User & Admin) | Tổng cộng |
|---|---:|---:|---:|---:|
| **CRITICAL (P0)** | 1 | 3 | 0 | **4** |
| **HIGH (P1)** | 6 | 2 | 2 | **10** |
| **MEDIUM (P2)** | 2 | 4 | 5 | **11** |
| **LOW (P3)** | 1 | 1 | 3 | **5** |
| **Tổng** | **10** | **10** | **10** | **30** |

*Ghi chú: Các mục có nhãn **[2-Model Confirmed]** là lỗi được cả 2 model phát hiện độc lập khi đọc mã nguồn.*

---

## 2. CRITICAL (P0 — Chặn Go-Live, Bắt Buộc Sửa Ngay)

### [SEC-C01] Refresh Token Reuse Revocation bị `@Transactional` Rollback, User bị Khóa vẫn Refresh được & Thiếu Row Lock
- **Phát hiện bởi**: Gemini 4 Carbon High + Coordinator Verified
- **Tệp nguồn**:
  - [RefreshTokenService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/security/refreshToken/service/RefreshTokenService.java#L49-L81)
  - [AuthenticationService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/user/service/AuthenticationService.java#L91-L106)
  - [RefreshTokenRepository.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/security/refreshToken/repository/RefreshTokenRepository.java#L14)
- **Nguyên nhân gốc & Tác động**:
  1. `AppException` kế thừa `RuntimeException`. Trong `RefreshTokenService.rotate()`, khi phát hiện refresh token đã bị thu hồi được dùng lại (`existing.isRevoked()`), hàm gọi `refreshTokenRepository.revokeAllActiveByUserId(...)` rồi `throw new AppException(ErrorCode.REFRESH_TOKEN_REUSED, ...)`. Vì cả `rotate()` và `AuthenticationService.refresh()` **không khai báo `noRollbackFor = AppException.class`**, Spring tự động **ROLLBACK** toàn bộ lệnh `revokeAllActiveByUserId(...)` — cơ chế chống tái sử dụng token bị vô hiệu hóa hoàn toàn trong DB!
  2. `AuthenticationService.refresh()` cấp access/refresh token mới mà **không kiểm tra `user.getStatus() == UserStatus.ACTIVE`**, nên tài khoản bị `LOCKED`/`DISABLED` vẫn gia hạn được phiên đăng nhập tới 30 ngày.
  3. `findByTokenHash()` không có `@Lock(LockModeType.PESSIMISTIC_WRITE)`: 2 request refresh đồng thời dùng cùng 1 token có thể cùng đọc `revoked == false` và sinh ra 2 chuỗi phiên song song.
- **Khắc phục**:
```java
// RefreshTokenRepository.java
@Lock(LockModeType.PESSIMISTIC_WRITE)
Optional<RefreshToken> findByTokenHash(String tokenHash);

// RefreshTokenService.java & AuthenticationService.java
@Transactional(noRollbackFor = AppException.class)
public AuthResponse refresh(String rawRefreshToken) {
    RefreshTokenService.RotationResult result = refreshTokenService.rotate(rawRefreshToken);
    User user = result.user();
    if (user.getStatus() != UserStatus.ACTIVE) {
        refreshTokenService.revokeAllForUser(user);
        throw new AppException(user.getStatus() == UserStatus.LOCKED
                ? ErrorCode.ACCOUNT_LOCKED : ErrorCode.ACCOUNT_DISABLED);
    }
    // ... issue new access token
}
```

---

### [SEC-C02] Dispute Refund Tạo Tiền Đúp (Double Payout) Do `EscrowService` Chưa Được Kết Nối `[2-Model Confirmed]`
- **Phát hiện bởi**: Gemini 4 Hydrogen High + Gemini 4 Carbon High
- **Tệp nguồn**:
  - [DisputeService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/dispute/service/DisputeService.java#L62-L167)
  - [OrderService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/order/service/OrderService.java#L317-L322)
  - [WalletService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/wallet/service/WalletService.java#L78-L103)
- **Nguyên nhân gốc & Tác động**:
  - `EscrowService` hiện không có caller nào ngoài `EscrowController`. Khi đơn hàng `COMPLETED`, `OrderService.confirmReceivedByBuyer()` cộng thẳng toàn bộ `order.getTotalAmount()` vào `sellerWallet.availableBalance` (rút được ngay lập tức, không trừ phí sàn và cũng trừ nhầm trợ giá voucher nền tảng vào tiền seller).
  - Trong khi đó, `DisputeService.createDispute()` yêu cầu `order.status == COMPLETED`, và khi Admin duyệt hoàn tiền (`giveDecisionForDispute()`), hệ thống gọi `walletService.creditDisputeRefund(...)` cộng tiền cho buyer **mà không phong tỏa hay trừ ví seller**. Kết quả: cả buyer và seller đều nhận đủ 100% giá trị đơn hàng (thất thoát trực tiếp 2x giá trị đơn cho sàn).
- **Khắc phục**:
  - Kết nối bắt buộc luồng `CheckoutPaymentService` / `OrderService` / `DisputeService` qua `EscrowService`: giữ tiền vào `heldBalance` khi thanh toán/thu COD -> chỉ `capture` sang `availableBalance` của seller sau khi hết `returnDeadline` mà không có tranh chấp -> khi mở dispute gọi `EscrowService.openDispute()`, và khi duyệt hoàn gọi `EscrowService.resolveDispute(..., REFUND_BUYER)` để đảm bảo tiền trả seller và tiền hoàn buyer loại trừ lẫn nhau.

---

### [SEC-C03] Seller Không Nhận Được Tiền Khi Admin Gọi `markDelivered` / `receivedCOD`, Đồng Thời Buyer Có Thể Tự Chốt COD Chưa Thu Tiền `[2-Model Confirmed]`
- **Phát hiện bởi**: Gemini 4 Hydrogen High + Gemini 4 Carbon High
- **Tệp nguồn**:
  - [OrderService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/order/service/OrderService.java#L146-L171)
  - [OrderService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/order/service/OrderService.java#L212-L228)
  - [OrderService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/order/service/OrderService.java#L285-L334)
  - [Order.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/order/entity/Order.java#L143-L149)
- **Nguyên nhân gốc & Tác động**:
  1. Cả `markDelivered()` (với `ONLINE_BANKING`) và `receivedCOD()` (với `COD`) đều gọi `order.confirmReceived()` chuyển thẳng trạng thái sang `COMPLETED` nhưng **không gọi `walletService.creditSellerPayout(...)`**. Sau đó nếu buyer gọi `confirmReceivedByBuyer()`, nhánh `if (order.getStatus() == OrderStatus.COMPLETED)` trả về sớm và bỏ qua bước cộng tiền -> seller mất trắng tiền đơn hàng.
  2. Ngược lại, với đơn `COD` đang ở `DELIVERED` nhưng Admin chưa gọi `receivedCOD`, buyer vẫn có thể tự gọi `confirmReceivedByBuyer()` (`L300-L322`) để đánh dấu `Payment = SUCCESSFUL` và cộng tiền ví cho seller dù đơn vị vận chuyển chưa hề thu tiền mặt!
- **Khắc phục**:
  - Không gọi `order.confirmReceived()` bên trong `markDelivered()`; giữ trạng thái `DELIVERED` cho đến khi buyer xác nhận hoặc job auto-complete chạy.
  - Với đơn `COD`, bắt buộc kiểm tra `payment.getStatus() == PaymentStatus.SUCCESSFUL` (do Admin/đối tác vận chuyển xác nhận `receivedCOD`) trước khi cho phép hoàn tất đơn và giải ngân/escrow.

---

### [SEC-C04] Module Hoa Hồng Thẩm Định (`AppraiserCommission`) Luôn Crash 500 & Sai Khóa Ngoại `User.id` vs `Appraiser.id`
- **Phát hiện bởi**: Gemini 4 Carbon High
- **Tệp nguồn**:
  - [AppraiserCommissionController.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/commission/controller/AppraiserCommissionController.java#L43-L50)
  - [AppraiserCommissionService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/commission/service/AppraiserCommissionService.java#L49-L85)
- **Nguyên nhân gốc & Tác động**:
  1. `AppraiserCommissionController.getAppraiserId()` gọi `UUID.fromString(authentication.getName())`. Tuy nhiên `CustomUserDetails.getUsername()` trả về **email**, khiến mọi request tới `/api/v1/appraiser/commissions/**` đều ném `IllegalArgumentException` -> HTTP 500.
  2. `AppraisalAssignment.appraiserId` lưu `users.id` (xác minh tại `AppraisalReportService#L132`), nhưng `AppraiserCommissionService.createCommission()` lại gọi `appraiserRepository.findById(assignment.getAppraiserId())` (tìm theo `appraisers.id` thay vì `findByUserId(...)`).
- **Khắc phục**:
  - Dùng `@AuthenticationPrincipal CustomUserDetails userDetails` trong `AppraiserCommissionController`, tra cứu `Appraiser` bằng `appraiserRepository.findByUserId(userDetails.getUserId())`, và đổi `createCommission()` sang `findByUserId(assignment.getAppraiserId())`.

---

## 3. HIGH (P1 — Cần Xử Lý Trước Khi Mở Production)

### [SEC-H01] Thiếu `setAllowCredentials(true)` Trong CORS Làm Hỏng Luồng Cookie `HttpOnly` Cross-Origin
- **Phát hiện bởi**: Gemini 4 Carbon High + Coordinator Verified
- **Tệp nguồn**:
  - [SecurityConfig.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/config/SecurityConfig.java#L129-L141)
  - [AuthController.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/user/controller/AuthController.java#L123-L131)
- **Vấn đề**: `AuthController` phát cookie `moldy_refresh` (`HttpOnly; Secure; SameSite=Strict; Path=/api/v1/auth`) và frontend gọi `withCredentials: true`, nhưng `SecurityConfig.corsConfigurationSource()` **không gọi `config.setAllowCredentials(true)`**. Khi FE và BE deploy ở khác origin (subdomain/domain riêng), trình duyệt sẽ chặn hoàn toàn response đăng nhập/refresh. Ngoài ra `SameSite=Strict` sẽ chặn cookie nếu FE và BE khác registrable domain.
- **Khắc phục**: Thêm `config.setAllowCredentials(true);` vào `SecurityConfig` (an toàn vì `allowedOrigins` đã được cấu hình tường minh, không dùng `*`) và cấu hình `SameSite` qua biến môi trường `${security.cookie.same-site:Lax}`.

---

### [SEC-H02] Lấy IP Từ `getRemoteAddr()` Sau Reverse Proxy Gây DoS Rate-Limit Toàn Hệ Thống & Tắt HSTS
- **Phát hiện bởi**: Gemini 4 Carbon High + Coordinator Verified
- **Tệp nguồn**:
  - [AuthController.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/user/controller/AuthController.java#L37-L117)
  - [PasswordResetController.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/user/controller/PasswordResetController.java#L28-L41)
  - [ProductController.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/product/controller/ProductController.java#L120-L127)
  - [application-prod.yaml](file:///c:/Do%20An%20Tot%20Nghiep/src/main/resources/application-prod.yaml#L1-L36)
- **Vấn đề**: `application-prod.yaml` không cấu hình `server.forward-headers-strategy` hay `server.tomcat.remoteip.*`. Sau Nginx/ALB/Cloudflare, `httpServletRequest.getRemoteAddr()` luôn trả về IP của reverse proxy -> mọi người dùng dùng chung **1 bucket rate-limit duy nhất** (`REGISTER_PER_IP` 5 req/phút sẽ khóa đăng ký toàn bộ hệ thống). Đồng thời `request.isSecure()` trả về `false` khiến Spring Security không gửi header `Strict-Transport-Security` (HSTS).
- **Khắc phục**: Thêm vào `application-prod.yaml`:
```yaml
server:
  forward-headers-strategy: native
  tomcat:
    remoteip:
      internal-proxies: "10\\.\\d+\\.\\d+\\.\\d+|172\\.(1[6-9]|2\\d|3[0-1])\\.\\d+\\.\\d+|127\\.0\\.0\\.1"
```
và bật tường minh HSTS trong `SecurityConfig`.

---

### [SEC-H03] Vượt Rate-Limit Login Bằng Hoa/Thường Email, Đổi Mật Khẩu Không Thu Hồi Phiên & Lỗi 500 BCrypt >72 Bytes
- **Phát hiện bởi**: Gemini 4 Carbon High
- **Tệp nguồn**:
  - [AuthenticationService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/user/service/AuthenticationService.java#L55-L58)
  - [UserService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/user/service/UserService.java#L114-L128)
  - [ChangePasswordRequest.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/user/dto/request/ChangePasswordRequest.java#L13-L14)
- **Vấn đề**:
  1. `AuthenticationService.login()` hash trực tiếp `request.email()` (phân biệt hoa/thường & khoảng trắng) cho `LOGIN_PER_ACCOUNT`, trong khi xác thực dùng `findByEmailIgnoreCase(email.trim())` -> chỉ cần đổi hoa/thường chữ cái là tạo được bucket rate-limit mới cho cùng 1 tài khoản.
  2. `UserService.changePassword()` không gọi `refreshTokenService.revokeAllForUser(user)` -> phiên cũ vẫn sống tới 30 ngày sau khi user đổi mật khẩu.
  3. Các DTO mật khẩu không giới hạn ≤72 UTF-8 bytes (`ChangePasswordRequest` và `LoginRequest` thậm chí không có `@Size(max=...)`), khiến `BCryptPasswordEncoder` ném `IllegalArgumentException` (HTTP 500).
- **Khắc phục**: Chuẩn hóa `request.email().trim().toLowerCase(Locale.ROOT)` trước `rateLimiter.check(...)`, gọi `refreshTokenService.revokeAllForUser(user)` trong `changePassword()`, và giới hạn mật khẩu tối đa 72 UTF-8 bytes trên mọi auth DTO.

---

### [SEC-H04] Race Condition Hủy vs Duyệt Rút Tiền, `MockPayoutService` Chạy Trên Prod & Thiếu Validate `EscrowHoldRequest.fee` `[2-Model Confirmed]`
- **Phát hiện bởi**: Gemini 4 Hydrogen High + Gemini 4 Carbon High
- **Tệp nguồn**:
  - [WithdrawalService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/wallet/service/WithdrawalService.java#L94-L111)
  - [WithdrawalService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/wallet/service/WithdrawalService.java#L198-L258)
  - [Withdrawal.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/wallet/entity/Withdrawal.java#L18-L54)
  - [MockPayoutService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/wallet/payout/MockPayoutService.java#L7-L17)
  - [EscrowService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/wallet/service/EscrowService.java#L40-L76)
  - [EscrowController.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/wallet/controller/EscrowController.java#L29)
- **Vấn đề**:
  1. `Withdrawal` không có `@Version` và `cancelMyWithdrawal()`/`approve()`/`complete()`/`reject()`/`fail()` đọc bằng `findById()` không khóa. Nếu user hủy rút tiền đồng thời lúc admin bấm `approve()`, `cancelMyWithdrawal()` hoàn tiền về `availableBalance` trong khi `approve()` vẫn chuyển trạng thái sang `PROCESSING`, sau đó `complete()` đẩy `pendingWithdrawBalance` xuống **số âm** (không có kiểm tra `>= 0`) và giải ngân khoản tiền đã được hoàn.
  2. `MockPayoutService` không có `@Profile("!prod")`; nếu bật auto-approval trên prod, hệ thống sẽ đánh dấu rút tiền `COMPLETED` mà không chuyển khoản thật.
  3. `EscrowController.hold()` thiếu `@Valid` và `EscrowService.hold()` không kiểm tra `fee != null && fee >= 0 && fee <= amount` cũng như `!buyerId.equals(sellerId)` (fee âm sẽ cộng dư tiền, fee > amount làm âm ví seller).
- **Khắc phục**: Thêm `@Version` trên `Withdrawal` + `@Lock(LockModeType.PESSIMISTIC_WRITE) findByIdForUpdate` trên mọi chuyển trạng thái rút tiền + kiểm tra `pendingWithdrawBalance >= amount`; gắn `@Profile({"local", "dev", "test"})` cho `MockPayoutService`; thêm `@Valid` và kiểm tra biên `fee` cho `EscrowService.hold()`.

---

### [SEC-H05] SePay Webhook Không Kiểm Tra Số Tài Khoản Nhận, Fallback `hmacSecret` Làm Static API Key & Lỗ Hổng Voucher/Offer `[2-Model Confirmed]`
- **Phát hiện bởi**: Gemini 4 Carbon High + Gemini 4 Hydrogen High
- **Tệp nguồn**:
  - [SePayWebhookVerifier.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/payment/webhook/sepay/SePayWebhookVerifier.java#L31-L73)
  - [PaymentTransactionService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/payment/service/PaymentTransactionService.java#L45-L114)
  - [CheckoutGroupService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/order/service/CheckoutGroupService.java#L146-L197)
  - [CheckoutExpirationService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/order/service/CheckoutExpirationService.java#L74-L87)
- **Vấn đề**:
  1. `application-prod.yaml` chỉ đặt `sePay.webhook.secret-key` (không đặt `api-key`). `SePayWebhookVerifier.verifyApiKey()` lại fallback dùng `hmacSecret` làm khóa static `Authorization: Apikey <hmacSecret>`, cho phép bỏ qua kiểm tra toàn vẹn body HMAC và cửa sổ chống replay 300 giây (`X-SePay-Timestamp`).
  2. `PaymentTransactionService.process()` không đối chiếu `incomingTransfer.accountNumber()` với `${sePay.bank.account}` — chuyển khoản vào tài khoản phụ/test trong cùng SePay vẫn có thể khớp đơn production.
  3. `VoucherService` không lưu bảng `voucher_redemptions(voucher_id, user_id)` nên 1 buyer có thể dùng lặp lại cùng 1 mã giảm giá nhiều lần; voucher giảm 100% ở `ONLINE_BANKING` tạo giao dịch `0 VND` bị kẹt vĩnh viễn.
  4. Hủy hoặc hết hạn checkout không xóa liên kết `Offer.checkoutGroupId`, làm cháy vĩnh viễn offer đã được đồng ý.
- **Khắc phục**: Bỏ fallback `hmacSecret` trong `verifyApiKey()`; bắt buộc kiểm tra `bankAccount.equals(incomingTransfer.accountNumber())`; bổ sung ràng buộc unique `(voucher_id, user_id)` và xử lý tự động đơn 0 VND; gỡ `Offer.checkoutGroupId` khi checkout hủy/hết hạn.

---

### [SEC-H06] WebSocket `/chat` Mở Wildcard Origin (`*`), Rớt Kết Nối Khi Access JWT Hết Hạn & Thiếu Validate Payload Chat
- **Phát hiện bởi**: Gemini 4 Carbon High + Coordinator Verified
- **Tệp nguồn**:
  - [WebSocketConfig.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/chat/config/WebSocketConfig.java#L26-L30)
  - [StompAuthInterceptor.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/chat/config/StompAuthInterceptor.java#L43-L94)
  - [SendMessageRequest.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/chat/dto/request/SendMessageRequest.java#L7-L11)
- **Vấn đề**:
  1. `registry.addEndpoint("/chat").setAllowedOriginPatterns("*").withSockJS()` mở origin toàn cục thay vì giới hạn theo `${app.cors.allowed-origins}`.
  2. `StompAuthInterceptor` lưu access token ban đầu của frame `CONNECT` vào session và gọi lại `jwtService.isTokenValid(token)` trên mỗi `SEND`/`SUBSCRIBE` — ngay khi access token hết hạn (60 giây theo `application.yaml` mặc định, hoặc 15 phút), phiên chat đang mở bị ngắt giữa chừng; đồng thời không kiểm tra quyền `CHAT_SEND`.
  3. `SendMessageRequest` không giới hạn `@Size` cho `content`, không rate-limit STOMP `SEND`, và không kiểm tra giao thức URL của `attachmentUrl` (tương tự `UpdateProfileRequest.avatarUrl` và `DisputeCreationRequest.imageUrls`).
- **Khắc phục**: Tiêm `${app.cors.allowed-origins}` vào `setAllowedOrigins(...)`; kiểm tra quyền `CHAT_SEND` khi `CONNECT` và xác thực trạng thái user còn `ACTIVE` trong DB (hoặc hỗ trợ làm mới token trên socket); thêm `@Size(max = 4000)` cho `content`, rate-limit STOMP `SEND`, và chỉ cho phép URL `https://` hoặc `StoredFile` ID.

---

### [SEC-H07] S3 Presigned PUT Thiếu `contentLength`, Tắt `S3FileCleanupJob` Trên Prod & Nguy Cơ OOM Khi Validate File
- **Phát hiện bởi**: Gemini 4 Carbon High + Coordinator Verified
- **Tệp nguồn**:
  - [S3FileStorageService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/common/storage/service/S3FileStorageService.java#L118-L132)
  - [FileContentValidator.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/common/storage/service/FileContentValidator.java#L68-L116)
  - [FileController.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/common/storage/controller/FileController.java#L34-L52)
  - [application.yaml](file:///c:/Do%20An%20Tot%20Nghiep/src/main/resources/application.yaml#L38-L40)
- **Vấn đề**:
  1. `PutObjectRequest.builder()` ký URL presigned **không ràng buộc `.contentLength(request.getFileSize())`**, nên client có thể upload file kích thước hàng GB thẳng lên S3 trước khi `confirmUpload()` kịp từ chối.
  2. Khi file bị từ chối hoặc bỏ dở, việc xóa object trên S3 phụ thuộc `S3FileCleanupJob` (`storage.cleanup.enabled=true`), nhưng giá trị mặc định trong `application.yaml` là `false` và không được bật trong `application-prod.yaml` -> rác S3 tồn đọng vĩnh viễn và tăng chi phí lưu trữ.
  3. `FileController` chưa có rate-limit, và `FileContentValidator` đọc toàn bộ PDF 20 MB vào RAM / giải mã ảnh tới 16 MP (~64 MB RGBA heap mỗi ảnh) mà không giới hạn đồng thời -> dễ gây OOM trên JVM.
- **Khắc phục**: Thêm `.contentLength(request.getFileSize())` vào `PutObjectRequest`; bật `storage.cleanup.enabled: ${STORAGE_CLEANUP_ENABLED:true}` trong `application-prod.yaml` kèm S3 Lifecycle Rule; thêm rate-limit cho `FileController` và giới hạn đồng thời bằng `Semaphore` trong `FileContentValidator`.

---

### [SEC-H08] Cấu Hình Mặc Định Chạy Profile `local`, JWT TTL 60 Giây & Container `Dockerfile` Chạy Quyền `root`
- **Phát hiện bởi**: Gemini 4 Carbon High + Coordinator Verified
- **Tệp nguồn**:
  - [application.yaml](file:///c:/Do%20An%20Tot%20Nghiep/src/main/resources/application.yaml#L17-L26)
  - [Dockerfile](file:///c:/Do%20An%20Tot%20Nghiep/Dockerfile#L21-L28)
  - [.env.example](file:///c:/Do%20An%20Tot%20Nghiep/.env.example#L1-L63)
- **Vấn đề**:
  1. `application.yaml` gán cứng `spring.profiles.active: local` và `access-token-expiration: 60000` (1 phút). Cả `Dockerfile` và `.env.example` đều không đặt `SPRING_PROFILES_ACTIVE=prod`. Nếu triển khai container quên truyền biến này, server sẽ chạy profile `local`: mở công khai Swagger UI (`/swagger-ui.html`, `/v3/api-docs`), rate-limit bằng RAM nội bộ, tắt outbox notification và để trống khóa SePay.
  2. `Dockerfile` chạy Java dưới user `root`, thiếu `-XX:MaxRAMPercentage=75.0`, và `.dockerignore` cần đảm bảo loại trừ `.env*`.
  3. Tệp `.env` local (không track trong Git) chứa credentials dev (`POSTGRES_PASSWORD=***REDACTED***`, `JWT_SECRET=***REDACTED***`, `ADMIN_PASSWORD=***REDACTED***`) — cần đảm bảo tuyệt đối không tái sử dụng trên production.
- **Khắc phục**: Đổi `application.yaml` thành `spring.profiles.active: ${SPRING_PROFILES_ACTIVE:prod}` và `access-token-expiration: ${JWT_ACCESS_TOKEN_EXPIRATION:900000}`; thêm non-root `USER app` vào `Dockerfile`; bổ sung `.env*` vào `.dockerignore`.

---

### [SEC-H09] Frontend: Lỗ Hổng URL Scheme (`javascript:` / `data:`) Trong `normalizeFileUrl`, Chat, Dispute & Appraisal Links
- **Phát hiện bởi**: Gemini 4 Hydrogen High + Coordinator Verified
- **Tệp nguồn**:
  - [fileUrl.js](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-User-Frontend/src/services/files/fileUrl.js#L2-L13)
  - [ChatMessage.jsx](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-User-Frontend/src/features/chat/components/ChatMessage.jsx#L91-L215)
  - [DisputeDetailModal.jsx](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-User-Frontend/src/features/disputes/components/DisputeDetailModal.jsx#L253-L265)
  - [SellerAppraisalAssignmentPage.jsx](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-User-Frontend/src/features/appraiser/pages/SellerAppraisalAssignmentPage.jsx#L198-L203)
- **Vấn đề**: `normalizeFileUrl()` cho phép đi qua nguyên vẹn mọi scheme (`data:`, `blob:`, `^[a-z][a-z\d+.-]*:` bao gồm `javascript:`). Phía Backend (`SendMessageRequest.attachmentUrl`, `DisputeCreationRequest.imageUrls`) cũng không kiểm tra protocol URL. Khi render trực tiếp vào `<a href={...}>`, người dùng bấm vào link đính kèm trong chat hoặc bằng chứng tranh chấp có thể kích hoạt thực thi script hoặc điều hướng nguy hiểm (Stored XSS).
- **Khắc phục**:
  - Ở Frontend, tạo helper dùng chung `toSafeHttpUrl(value)` chỉ chấp nhận protocol `http:` / `https:` (hoặc đường dẫn tương đối bắt đầu bằng `/`), áp dụng cho toàn bộ `href`/`src` xuất phát từ API/WebSocket.
  - Ở Backend, kiểm tra chặt protocol `https:` (hoặc chỉ nhận `StoredFile` ID) trên `SendMessageRequest.attachmentUrl`, `DisputeCreationRequest.imageUrls`, và `UpdateProfileRequest.avatarUrl`.

---

### [SEC-H10] Admin Frontend: Commit Tệp `.env` Vào Git & Hardcode IP Server (`http://13.126.191.203:8080`) Trong `.env.example`
- **Phát hiện bởi**: Gemini 4 Hydrogen High + Coordinator Verified
- **Tệp nguồn**:
  - [Moldy-Market-Admin-Frontend/.env](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/.env#L1-L4)
  - [Moldy-Market-Admin-Frontend/.env.example](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/.env.example#L1-L2)
  - [Moldy-Market-Admin-Frontend/.gitignore](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/.gitignore#L13)
- **Vấn đề**: `.gitignore` chỉ bỏ qua `*.local` mà không bỏ qua `.env`, dẫn đến tệp `.env` đang bị track trong Git; đồng thời `.env.example` lộ trực tiếp địa chỉ IP máy chủ thực (`http://13.126.191.203:8080`) qua HTTP không mã hóa.
- **Khắc phục**: Chạy `git rm --cached .env`, thêm `.env` và `!.env.example` vào `.gitignore`, đổi `API_PROXY_TARGET` trong `.env.example` về `http://localhost:8080`.

---

## 4. MEDIUM (P2 — Khuyến Nghị Sửa Trước / Ngay Đợt Phát Hành Đầu)

| ID | Thành phần | Mô tả ngắn & Tệp nguồn | Hướng khắc phục |
|---|---|---|---|
| **SEC-M01** | Backend Auth | **Lỗi cooldown quên mật khẩu & lộ tồn tại tài khoản (Enumeration Oracle)**: [PasswordResetService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/user/service/PasswordResetService.java#L42-L55) so sánh `otp.getExpiresAt().plusSeconds(60)` (6 phút) thay vì `getSentAt().plusSeconds(60)` và ném `OTP_RESEND_TOO_SOON` cho tài khoản tồn tại trong khi trả 200 OK cho email không tồn tại. | Sửa thành `otp.getSentAt().plusSeconds(60)` và `return;` im lặng để giữ response đồng nhất. Xóa import thừa AWS SDK dòng 17. |
| **SEC-M02** | Backend Security | **Rule `GET /api/v1/stores/{id}` trùng lặp che mất `/my-store` & Staff của Store bị khóa vẫn giữ quyền**: [SecurityConfig.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/config/SecurityConfig.java#L86-L93), [CustomUserDetailsService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/security/user/CustomUserDetailsService.java#L95-L103). Dòng 93 làm `/stores/my-store` trả 403 thay vì 401 (hỏng auto-refresh FE); staff của cửa hàng `BLOCKED` vẫn được nạp authority. | Xóa dòng 93 ở `SecurityConfig`; bổ sung các public GET còn thiếu; lọc `staff.getStore().getStatus() != StoreStatus.BLOCKED` trong `CustomUserDetailsService`. |
| **SEC-M03** | Backend Wallet | **`Withdrawal.idempotencyKey` unique toàn cục & đụng namespace `WalletTransaction`**: [WithdrawalService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/wallet/service/WithdrawalService.java#L64-L73), `#L145`. Hai user chọn trùng key gây `FORBIDDEN`; key thô có thể va chạm với key hệ thống (`hold:...`, `order-payout:...`). | Đổi unique constraint sang `(wallet_id, idempotency_key)` và thêm tiền tố `"wd-hold:" + wallet.getId() + ":"` khi ghi `WalletTransaction`. |
| **SEC-M04** | Backend Access Control | **Lệch phân quyền Store Staff / Owner** `[2-Model Confirmed]`: [AppraisalInvitationService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/appraisal/invitation/service/AppraisalInvitationService.java#L44-L174), [OrderService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/order/service/OrderService.java#L137-L182), [StoreReviewService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/review/service/StoreReviewService.java#L115). Controller cấp quyền staff nhưng Service chỉ kiểm tra `ownerId`/`sellerId`; `replyToReview` cho phép ghi đè phản hồi cũ. | Sử dụng `requestService.isSellerSide(...)` và `storeAccessGuard.hasStorePermission(...)` thống nhất; chặn ghi đè reply khi đã tồn tại. |
| **SEC-M05** | Backend Analytics | **Lộ lịch sử giá của sản phẩm ẩn/chờ duyệt/đã xóa** `[2-Model Confirmed]`: [BuyerAnalyticsService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/analytics/buyer/service/BuyerAnalyticsService.java#L26-L43). Mọi user đăng nhập đều đọc được tên & lịch sử giá của sản phẩm `HIDDEN`/`DELETED`/`PENDING_APPRAISAL`/`REMOVED`. | Bắt buộc kiểm tra `ProductService.isPubliclyVisible(productId)` (hoặc chỉ cho chủ shop/moderator). |
| **SEC-M06** | Backend Offer & Test | **Race condition vượt giới hạn 3 Offer & `TestController` mở trên Production** `[2-Model Confirmed]`: [OfferService.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/offer/service/OfferService.java#L82-L133), [TestController.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/controller/TestController.java#L15-L31). | Khóa sản phẩm (`findByIdForUpdate`) hoặc tạo partial unique index `(buyer_id, product_id)` cho trạng thái `PENDING`/`ACCEPTED`; xóa `TestController` hoặc giới hạn `@Profile({"local", "dev"})`. |
| **SEC-M07** | Admin Frontend | **Thiếu fail-fast khi `VITE_API_BASE_URL` trống ở production**: [client.js](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/src/services/api/client.js#L6-L11). Nếu build tĩnh quên set biến này, Admin FE âm thầm gửi token/mật khẩu về chính static host. | Áp dụng kiểm tra khởi động bắt buộc `https://` như User Frontend (`Moldy-Market-User-Frontend/src/services/api/client.js#L6-L18`). |
| **SEC-M08** | Admin Frontend | **Thiếu route guard theo từng quyền chi tiết & gọi query vô điều kiện**: [AppRoutes.jsx](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/src/app/router/AppRoutes.jsx#L41-L71), [AdminLayout.jsx](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/src/app/layouts/AdminLayout.jsx#L35-L104). Các trang `/disputes`, `/withdrawals`, `/vouchers` không có guard theo permission trên router nên bắn API thừa trước khi nhận 403. | Thêm `<RequirePermission permission="..." />` cho từng route, gắn `permission` cho mọi mục `NAV_GROUPS`, và bật `enabled` theo quyền trên các hook query. |
| **SEC-M09** | User Frontend | **Bundle User Frontend công khai chứa route `/admin/appraisers`, `/admin/commissions`**: [routes.js](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-User-Frontend/src/app/router/routes.js#L200-L230), [RequireAdminRole.jsx](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-User-Frontend/src/app/router/RequireAdminRole.jsx#L1-L5). Phơi bày cấu trúc API nội bộ Admin ra bundle công khai. | Gỡ bỏ toàn bộ `/admin/*` routes, pages và admin service khỏi `Moldy-Market-User-Frontend`. |
| **SEC-M10** | Both Frontends | **Lưu Access JWT trong `localStorage`**: [User tokenStorage.js](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-User-Frontend/src/lib/tokenStorage.js#L1-L43), [Admin tokenStorage.js](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/src/lib/tokenStorage.js#L1-L50). Nếu phát sinh XSS trên origin, script có thể đọc trực tiếp JWT của User/Admin. | Giữ Access Token trong bộ nhớ RAM (in-memory closure/store), khôi phục phiên lúc load trang bằng cookie `HttpOnly` qua `/api/v1/auth/refresh`, đồng bộ đăng xuất giữa các tab bằng `BroadcastChannel`. |
| **SEC-M11** | Both Frontends | **Thiếu Content Security Policy (CSP) & Security Headers**: [User index.html](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-User-Frontend/index.html#L1-L17), [Admin index.html](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/index.html#L1-L17). | Cấu hình header `Content-Security-Policy` (`default-src 'self'; script-src 'self'; object-src 'none'; frame-ancestors 'none'`), `X-Content-Type-Options: nosniff`, `Referrer-Policy: strict-origin-when-cross-origin` tại Nginx/CDN. |

---

## 5. LOW & Hygiene (P3 — Nên Dọn Dẹp Cho Sạch Production)

1. **[SEC-L01] Backend — Unbounded Lists, Unsanitized `Sort`, Unescaped `LIKE`, Lệch Cột `Product.description` & Thiếu Handler Lỗi**:
   - Danh sách không phân trang (nguy cơ tràn RAM/chậm DB): `StoreReviewService.getStoreReviews` (endpoint công khai), `PaymentService`, `WalletService.getMyTransactions`, `WithdrawalService`, `DisputeService`, `VoucherService`.
   - Truyền trực tiếp `Pageable` không whitelist field `Sort` ở 7 controller `appraisal/*` & `appraiser/*` (nên áp dụng allowlist như `ProductService.validateSort`).
   - `StoreOrderService.java#L78-L80` ghép `"%" + keyword + "%"` không escape ký tự `%`, `_` (nên dùng `LikePatternUtils.toContainsPattern`).
   - [Product.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/product/entity/Product.java#L42) định nghĩa `@Column(nullable = false, length = 150)` nhưng `CreateProductRequest` cho phép tới `2000` ký tự và không có `@NotBlank` -> gây lỗi 409 DB.
   - [GlobalExceptionHandler.java](file:///c:/Do%20An%20Tot%20Nghiep/src/main/java/com/moldy/moldymarket/common/exception/GlobalExceptionHandler.java#L104-L128) chưa bắt `ResponseStatusException`, `EntityNotFoundException`, `IllegalArgumentException`, `IllegalStateException` -> biến lỗi 400/404 thành 500.
2. **[SEC-L02] Backend Infra — Redis TLS & Workspace Hygiene**:
   - [application-prod.yaml](file:///c:/Do%20An%20Tot%20Nghiep/src/main/resources/application-prod.yaml#L25-L29) chưa khai báo `spring.data.redis.ssl.enabled` (nên bật `true` nếu dùng AWS ElastiCache in-transit encryption).
   - `.gitignore` của Backend còn thiếu `node_modules/`, `.checkout-integration-backup-*/`, `*.log`.
3. **[SEC-L03] Admin Frontend — Tham Số Path Không Encode & `action` Không Validate**:
   - [adminDisputeService.js](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/src/services/disputes/adminDisputeService.js#L55-L71), [adminWithdrawalService.js](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/src/services/withdrawals/adminWithdrawalService.js#L32-L67), [adminAppraiserService.js](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/src/services/appraisers/adminAppraiserService.js#L26-L32). Bọc ID bằng `encodeURIComponent(...)` và allowlist `action`.
4. **[SEC-L04] Admin Frontend — Tương Thích Trình Duyệt `URL.parse()`**:
   - [LoginPage.jsx](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/src/features/auth/pages/LoginPage.jsx#L26-L39) dùng `URL.parse(...)` (chỉ hỗ trợ Chrome/Firefox 126+, Safari 18+). Đổi sang `try { new URL(...) } catch` như User Frontend.
5. **[SEC-L05] Frontend Hygiene — Thư Mục Lồng Trùng Lặp, File Thừa & `setState` Khi Render**:
   - Xóa các thư mục lồng lặp đang track trong Git (`Moldy-Market-User-Frontend/Moldy-Market-User-Frontend/`, `Moldy-Market-Admin-Frontend/Moldy-Market-Admin-Frontend/`), xóa file placeholder [UsersPage.jsx](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-Admin-Frontend/src/features/users/pages/UsersPage.jsx#L1-L37), và chuyển `setShouldCheck(false)` trong [GuestOnly.jsx](file:///c:/Do%20An%20Tot%20Nghiep%20-%20frontend/Moldy-Market-User-Frontend/src/app/router/GuestOnly.jsx#L16-L19) vào `useEffect`.

---

## 6. Các Lớp Bảo Mật Đã Làm Tốt (Verified Strong Controls)

- **Chống SQL Injection & Pagination Cap**: `ProductSearchRepository` / `ProductSearchSql` dùng `NamedParameterJdbcTemplate` với tham số bind và enum allowlist cho `ORDER BY`; `PaginationConfig` khóa `MAX_PAGE_SIZE = 100`; `application-prod.yaml` bật `ddl-auto: validate`, `open-in-view: false`, `sslmode: verify-full`.
- **JWT & CSRF Header Guard**: `JwtService` yêu cầu HMAC secret ≥32 bytes, kiểm tra claim `tokenType == "ACCESS"`; các endpoint dùng cookie `/api/v1/auth/{login,refresh,logout}` yêu cầu custom header `X-Moldy-Auth: 1`.
- **Checkout & Voucher Atomicity**: `CheckoutGroupService` tính toàn bộ tiền ở server (không tin giá từ client), khóa sản phẩm theo thứ tự UUID tránh deadlock, và `VoucherRepository` cập nhật tồn voucher bằng SQL có điều kiện nguyên tử (`reserveOne`/`consumeOne`).
- **STOMP Channel Authorization**: `StompAuthInterceptor` xác thực quyền thành viên phòng chat (`conversationService.isParticipant(...)`) trên mọi lệnh `SUBSCRIBE` tới `/topic/conversations/{uuid}`.
- **Frontend XSS / CSV / Open Redirect Baseline**: Không có `dangerouslySetInnerHTML`, `innerHTML`, `eval`, hay source map `.map` rò rỉ trong `dist/`; không truyền JWT qua URL query string; Admin CSV export (`csvExport.js`) đã chống Formula Injection (`=`, `+`, `-`, `@`); kiểm tra same-origin cho `returnPath` khi login; mọi `target="_blank"` đều có `rel="noopener noreferrer"`.
- **Notification Lambda & Systemd**: `BrevoEmailService` gửi email dạng `textContent` thuần (tránh HTML injection), có idempotency DynamoDB; `deploy/moldy-market.service.example` cấu hình cứng `UMask=0077`, `NoNewPrivileges=true`, `ProtectSystem=full`.

---

## 7. Checklist Hành Động Trước Khi Deploy Production

1. **Bắt buộc xong trước Go-Live (P0)**: `SEC-C01` (Refresh Token `noRollbackFor` + row lock + active check), `SEC-C02` (kết nối `EscrowService` vào Order/Dispute), `SEC-C03` (sửa luồng `markDelivered`/`receivedCOD`/`confirmReceivedByBuyer`), `SEC-C04` (sửa `AppraiserCommission`).
2. **Triển khai an toàn hạ tầng & bảo mật biên (P1)**: `SEC-H01` (CORS `allowCredentials`), `SEC-H02` (`forward-headers-strategy: native` + trusted proxy + HSTS), `SEC-H03` (chuẩn hóa email rate-limit + revoke session khi đổi mật khẩu + giới hạn BCrypt 72B), `SEC-H04` (khóa bi quan Withdrawal + chặn `MockPayoutService` ở prod + validate Escrow fee), `SEC-H05` (SePay account + bỏ fallback static key + per-user voucher), `SEC-H06` (WebSocket origin + payload limits), `SEC-H07` (S3 `contentLength` + bật `S3FileCleanupJob` + `Semaphore`), `SEC-H08` (profile `prod` mặc định + non-root Docker), `SEC-H09` (`toSafeHttpUrl` FE + validate URL BE), `SEC-H10` (gỡ `.env` khỏi git Admin FE & xoay/xóa IP cứng).
3. **Củng cố chiều sâu (P2/P3)**: Chuyển Access Token sang in-memory, bật CSP header trên Nginx/CDN, xóa route `/admin/*` khỏi User FE, thêm guard permission chi tiết trên Admin FE, và hoàn thiện phân trang/Sort allowlist ở Backend.
