# MoldyMarket — Authentication & Token Walkthrough

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`AuthController.java`, `AuthenticationService.java`, `EmailVerificationService.java`, `PasswordResetController.java`, `JwtService.java`, `RefreshTokenService.java`, `JwtAuthenticationFilter.java`)

---

## 1. Kiến trúc Token & Dual Cookie Isolation

| Thành phần | Định dạng | TTL mặc định | Nơi lưu trữ | Ghi chú |
| :--- | :--- | :--- | :--- | :--- |
| **Access Token** | JWT (`HS256`, jjwt `0.12.6`) | `900000ms` (15 phút) | Phía client (`Authorization: Bearer <token>`) | Payload chứa `sub` (userId), `email`, `tokenType: "ACCESS"`, `iat`, `exp`. **Không** lưu role hay permissions vào JWT. |
| **User Refresh Token** | Cookie **`moldy_refresh`** (64 bytes `SecureRandom` Base64Url) | `2592000000ms` (30 ngày) | `HttpOnly; Secure; SameSite=${security.cookie.same-site:Lax}; Path=/api/v1/auth` | Dùng khi client gửi header `X-Moldy-Auth: 1`. DB chỉ lưu **SHA-256 hex (`token_hash`)**. |
| **Admin Refresh Token** | Cookie **`moldy_admin_refresh`** (cùng định dạng) | `2592000000ms` (30 ngày) | `HttpOnly; Secure; SameSite=${security.cookie.same-site:Lax}; Path=/api/v1/auth` | Dùng khi Admin Portal gửi header `X-Moldy-Auth: admin`. Ngăn phiên User và Admin ghi đè lẫn nhau. |

---

## 2. Các luồng xác thực chính (`/api/v1/auth/**`)

### 2.1 Đăng ký & Xác minh Email OTP
1. **`POST /api/v1/auth/register`** `{ email, password, fullName, phone? }`
   - Rate limit `REGISTER_PER_IP` (5/1p). Email chuẩn hóa lowercase/trim.
   - Nếu email đã tồn tại và đang `PENDING_VERIFICATION` → trả `403 AUTH_008` (`EMAIL_NOT_VERIFIED`). Nếu đã tồn tại `ACTIVE`/`LOCKED` → `409 AUTH_002`.
   - Hash mật khẩu bằng BCrypt, tạo `User(status = PENDING_VERIFICATION)`, gán role `USER`, tạo `Wallet` mặc định, sinh OTP 6 chữ số (hash lưu `email_verification_otps`, TTL `300s`) và gửi email (Brevo / Mailpit). Trả `201 Created` (`RegisterResponse`, chưa có token).
2. **`POST /api/v1/auth/verify-email`** `{ email, code }` *(hoặc kèm thông tin theo DTO `VerifyEmailRequest`)*
   - Rate limit `OTP_VERIFY_PER_IP` / `OTP_VERIFY_PER_EMAIL`; sai tối đa 5 lần (`429 AUTH_011`). Đúng mã → kích hoạt `UserStatus.ACTIVE`.
3. **`POST /api/v1/auth/resend-verification`** `{ email }`
   - Rate limit `OTP_SEND_PER_IP` / `OTP_SEND_PER_EMAIL` và giãn cách gửi tối thiểu 60 giây (`429 AUTH_012`).

### 2.2 Đăng nhập (`POST /api/v1/auth/login`)
- Bắt buộc header `X-Moldy-Auth: 1` (User) hoặc `X-Moldy-Auth: admin` (Admin), nếu thiếu/sai trả `400 INVALID_REQUEST`.
- Rate limit `LOGIN_PER_IP` (30/5p) và `LOGIN_PER_ACCOUNT` (10/15p).
- `AuthenticationManager` kiểm tra email, BCrypt password, `isEnabled()` (`ACTIVE`), `isAccountNonLocked()` (`!= LOCKED`).
- Thành công → trả JSON **`AccessTokenResponse`** (chứa `userId`, `email`, `fullName`, `accessToken`, `tokenType`, **không** trả raw refresh token trong JSON body), đặt cookie `moldy_refresh` hoặc `moldy_admin_refresh` tương ứng với header `X-Moldy-Auth`, kèm `Cache-Control: no-store`.

### 2.3 Xác thực mỗi Request (`JwtAuthenticationFilter`)
1. Đọc header `Authorization: Bearer <jwt>`.
2. Parse & verify chữ ký `HS256` + `exp`, rút `userId`, gọi `CustomUserDetailsService.loadUserById(userId)`.
3. Kiểm tra `jwtService.isTokenValid(token)` (`tokenType == "ACCESS"`), `userDetails.isEnabled()`, `userDetails.isAccountNonLocked()`.
4. Đặt `UsernamePasswordAuthenticationToken` chứa tập `GrantedAuthority` mới nhất từ DB vào `SecurityContextHolder`.
5. Nếu request vào endpoint yêu cầu đăng nhập mà chưa xác thực → `CustomAuthenticationEntryPoint` trả `401` (`UNAUTHENTICATED`). Nếu thiếu quyền → `CustomAccessDeniedHandler` trả `403` (`ACCESS_DENIED`), hoặc `GlobalExceptionHandler` xử lý `AppException`/`AccessDeniedException`.

### 2.4 Xoay vòng Refresh Token & Phát hiện đánh cắp (`POST /api/v1/auth/refresh`)
1. Bắt buộc header `X-Moldy-Auth` (`"1"` hoặc `"admin"`) để xác định đọc cookie `moldy_refresh` hay `moldy_admin_refresh`.
2. Tính `SHA-256` giá trị cookie, tra `refresh_tokens`:
   - Không có → `401 AUTH_005` (`REFRESH_TOKEN_INVALID`).
   - Tài khoản không ở `ACTIVE` → `403`.
   - Đã hết hạn → `401 AUTH_006` (`REFRESH_TOKEN_EXPIRED`).
   - **`existing.isRevoked() == true` (Replay Attack):** `RefreshTokenService.rotate` (`noRollbackFor = SessionRevokedException.class`) thu hồi **toàn bộ refresh token đang hoạt động của user** (`revokeAllActiveByUserId`) và trả `401` (`SessionRevokedException` / `AUTH_007`).
3. Hợp lệ → revoke token cũ (`replacedByTokenHash = newHash`), tạo token mới 30 ngày, cập nhật cookie HttpOnly tương ứng và trả `AccessTokenResponse` mới kèm `Cache-Control: no-store`.

### 2.5 Đăng xuất & Quên mật khẩu
- **`POST /api/v1/auth/logout`:** Yêu cầu `X-Moldy-Auth` (`"1"`/`"admin"`), thu hồi token ứng với cookie hiện tại trong DB (idempotent) và trả cookie `Max-Age=0` xóa phiên phía trình duyệt.
- **`POST /api/v1/auth/forgot-password` & `POST /api/v1/auth/reset-password` (`PasswordResetController`):** Sinh OTP qua email và cho phép đặt mật khẩu mới cho tài khoản đủ điều kiện.

---

## 3. Bảng Error Codes Auth chính

| Enum (`ErrorCode`) | Code | HTTP | Mô tả |
| :--- | :--- | :--- | :--- |
| `INVALID_CREDENTIALS` | `AUTH_001` | 401 | Sai email hoặc mật khẩu |
| `EMAIL_ALREADY_EXISTS` | `AUTH_002` | 409 | Email đã tồn tại |
| `ACCOUNT_LOCKED` | `AUTH_003` | 403 | Tài khoản đang bị khóa (`LOCKED`) |
| `ACCOUNT_DISABLED` | `AUTH_004` | 403 | Tài khoản bị vô hiệu / chưa kích hoạt |
| `REFRESH_TOKEN_INVALID` | `AUTH_005` | 401 | Refresh token không hợp lệ hoặc thiếu |
| `REFRESH_TOKEN_EXPIRED` | `AUTH_006` | 401 | Refresh token hết hạn 30 ngày |
| `REFRESH_TOKEN_REUSED` | `AUTH_007` | 401 | Phát hiện dùng lại refresh token đã rotation |
| `EMAIL_NOT_VERIFIED` | `AUTH_008` | 403 | Email chưa xác minh OTP |
| `OTP_INVALID` / `OTP_EXPIRED` | `AUTH_009` / `AUTH_010` | 400 | Mã OTP sai hoặc hết hạn |
| `OTP_ATTEMPTS_EXCEEDED` / `OTP_RESEND_TOO_SOON` | `AUTH_011` / `AUTH_012` | 429 | Nhập sai OTP quá số lần / gửi lại quá nhanh |
| `EMAIL_DELIVERY_FAILED` | `AUTH_013` | 503 | Gửi email OTP thất bại |
