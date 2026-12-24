# Moldy Market — Security Design

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`, `219d415`, `b7b897f`)
> **Mức áp dụng:** Production hardening (`c252aaa`, `6f54736`, `8ec8e0f`, `e396fa4`) đã được hợp nhất hoàn toàn.

---

## 1. Authentication & Session Isolation

### 1.1 Email + Password + Email OTP
- Mật khẩu hash bằng **`BCryptPasswordEncoder`** (`SecurityConfig.passwordEncoder()`).
- Đăng ký (`POST /api/v1/auth/register`) đặt `UserStatus.PENDING_VERIFICATION` và gửi **OTP 6 chữ số** qua Email (`EmailVerificationOtp`, TTL 300s, sai tối đa 5 lần, resend tối thiểu 60s). User chưa verify không thể login (`403 AUTH_008` / `ACCOUNT_DISABLED`).
- Quên mật khẩu (`POST /api/v1/auth/forgot-password`, `POST /api/v1/auth/reset-password`) dùng OTP 6 chữ số qua Email (Brevo trên `prod`, Mailpit trên `local`).
- *(Google OAuth 2.0 và SMS OTP / Admin 2FA OTP chưa triển khai trong bản hiện hành.)*

### 1.2 JWT Access Token & Dual HttpOnly Refresh Cookies

| Token / Cookie | Thuật toán / Cơ chế | TTL mặc định | Nơi lưu |
| :--- | :--- | :--- | :--- |
| **Access Token** | JWT `HS256` (`jjwt 0.12.6`), secret cấu hình qua `${JWT_SECRET}` | 15 phút (`900000ms`) | Bộ nhớ / tokenStorage phía client (`Authorization: Bearer ...`) |
| **User Refresh Cookie** | `moldy_refresh` — Opaque random 64 bytes (`SecureRandom`), lưu SHA-256 hex trong `refresh_tokens` | 30 ngày (`2592000000ms`) | `HttpOnly`, `Secure`, `SameSite=${security.cookie.same-site:Lax}`, `Path=/api/v1/auth` |
| **Admin Refresh Cookie** | `moldy_admin_refresh` — Tách riêng khỏi User bằng header `X-Moldy-Auth: admin` | 30 ngày | `HttpOnly`, `Secure`, `SameSite=${security.cookie.same-site:Lax}`, `Path=/api/v1/auth` |

- **CSRF Header (`AuthController`):** Các endpoint `/login`, `/refresh`, `/logout` bắt buộc header `X-Moldy-Auth` có giá trị `"1"` (User) hoặc `"admin"` (Admin), nếu sai trả `400 COMMON_002`.
- **Rotation & Reuse Detection (`RefreshTokenService`):** Mỗi lần `/refresh` thu hồi token cũ (`revoked=true`, ghi `replacedByTokenHash`) và phát hành token mới. Nếu dùng lại token đã thu hồi, hệ thống thu hồi **toàn bộ refresh token đang hoạt động của user đó** (`AUTH_007`).

---

## 2. Authorization & Guard Layers

- **Method Security (`@EnableMethodSecurity`):** Toàn bộ 45 controller dùng `@PreAuthorize` kiểm tra `hasAuthority(...)` trên 37 `PermissionConstants` (và `hasRole('ADMIN')` cho nhóm Admin nhạy cảm).
- **Dynamic DB Verification (`JwtAuthenticationFilter` + `CustomUserDetailsService`):** Mỗi request hợp lệ đều đọc lại User, `user_roles`, `role_permissions` (`FULL` & `CONDITIONAL`) và `store_staff_permissions` (chỉ nạp khi `store.status == ACTIVE`). Tài khoản `LOCKED` hoặc bị tắt bị chặn ngay lập tức.
- **Timed Lock & Store Cascade (`AdminUserController`, `UserLockExpirationScheduler`):** Khóa tài khoản có thể đặt `durationMinutes` (`locked_until`), tự động thu hồi mọi refresh token, khóa gian hàng nếu là `OWNER` (`blockedByOwnerLock = true`), và tự động mở khóa khi hết hạn (scheduler chạy mỗi 60s).
- **Store Isolation (`StoreAccessGuard`):** Bảo vệ mọi thao tác cửa hàng theo cặp `(storeId, permissionCode)` tránh việc nhân viên dùng quyền `USER` mặc định truy cập tài nguyên của cửa hàng.
- **Purchase & Chat Guards:**
  - `CART_001` / `ORDER_012` / `OFF_002`: Cấm chủ shop và nhân viên gian hàng tự mua, thêm giỏ hoặc gửi offer cho sản phẩm của chính mình / shop mình.
  - `ChatAccessPolicy`: Cấm chat khách hàng nội bộ giữa nhân viên và chủ gian hàng cùng shop (`CHAT_STORE_MEMBER`), chỉ cho chat khi hai user ở trạng thái `ACTIVE` và cuộc hội thoại `ACTIVE`.
  - `Appraisal`: Chặn shop bị từ chối 3 lần trong 24h (`APPRAISAL_SHOP_COOLDOWN`); kiểm tra thành viên shop khi ứng tuyển/nhận thẩm định.

---

## 3. Network, CORS, Rate Limiting & Data Protection

### 3.1 Rate Limiting (Bucket4j `8.14.0` + Redis 7 / Memory)
Cấu hình trong `common/ratelimit/RateLimitPolicy.java`:

| Policy | Giới hạn | Chu kỳ |
| :--- | ---: | :--- |
| `LOGIN_PER_IP` | 30 | 5 phút |
| `LOGIN_PER_ACCOUNT` | 10 | 15 phút |
| `REGISTER_PER_IP` | 5 | 1 phút |
| `PRODUCT_CREATE` | 10 | 1 phút |
| `SUGGEST_PER_IP` | 60 | 1 phút |
| `SEARCH_PER_IP` | 120 | 1 phút |
| `CHAT_SEND` | 60 | 1 phút |
| `FILE_UPLOAD_START` | 30 | 1 phút |
| `FILE_UPLOAD_CONFIRM` | 30 | 1 phút |
| `OTP_SEND_PER_IP` | 10 | 10 phút |
| `OTP_SEND_PER_EMAIL` | 5 | 1 giờ |
| `OTP_VERIFY_PER_IP` | 30 | 5 phút |
| `OTP_VERIFY_PER_EMAIL` | 10 | 15 phút |

### 3.2 CORS & Reverse Proxy (`SecurityConfig`, `application-prod.yaml`)
- CORS `/api/**`: `allowedOrigins = ${app.cors.allowed-origins}`, `allowCredentials = true`, `allowedMethods = GET, POST, PUT, PATCH, DELETE, OPTIONS`, `allowedHeaders = Authorization, Content-Type, Accept, X-Moldy-Auth`, `exposedHeaders = Retry-After`.
- Prod cấu hình `server.forward-headers-strategy: native` + `TRUSTED_REVERSE_PROXY_REGEX` để giới hạn tin cậy header `X-Forwarded-*` chỉ từ proxy/ALB hợp lệ.
- Production DB bắt buộc `sslmode=verify-full` kèm `DB_SSL_ROOT_CERT`; Redis prod bật SSL.

### 3.3 SePay Webhook Security (`SePayWebhookVerifier`)
Chấp nhận hai cơ chế xác thực tại `POST /api/v1/payment_transactions/webhook/{provider}`:
1. **HMAC-SHA256:** Header `X-SePay-Signature` (`sha256=<hex(HMAC(secret, timestamp + "." + rawBody))>`) và `X-SePay-Timestamp` lệch tối đa `±300s`, so sánh constant-time bằng `MessageDigest.isEqual`.
2. **API Key:** Header `Authorization: Apikey <key>` khớp `${SEPAY_WEBHOOK_API_KEY}` bằng `MessageDigest.isEqual`.
3. Chống xử lý trùng bằng constraint `uq_provider_ref(provider, external_id)` và khóa checkout/payment/product theo thứ tự định sẵn.

### 3.4 Storage & Frontend CSP Hardening
- **Backend File Upload (`FileContentValidator`):** Đọc file thực tế trên S3 sau khi upload presigned URL bằng **ImageIO (`webp-imageio`)** (chỉ nhận `jpeg`/`png`/`webp`, tối đa `16_000_000` pixel) và **Apache PDFBox `3.0.8`** (`Loader.loadPDF`). File không hợp lệ chuyển trạng thái `REJECTED` và được `S3FileCleanupJob` xóa.
- **WebSocket STOMP (`StompAuthInterceptor`):** Xác thực JWT trên `CONNECT`, `SEND` và `SUBSCRIBE`; kiểm tra hội thoại & thành viên trước khi chuyển tiếp frame.
- **Frontend Build Guard (`vite.config.js` & `deploy/cloudfront/frontend-security-headers.yaml`):** Bắt buộc `VITE_API_BASE_URL` phải là `https://...` khi build; chèn meta CSP (`script-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'`), `Referrer-Policy: strict-origin-when-cross-origin`, và CloudFront policy (`HSTS`, `X-Frame-Options: DENY`, `X-Content-Type-Options`).
