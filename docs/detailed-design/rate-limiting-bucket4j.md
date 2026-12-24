# Rate Limiting & Bucket4j — Technical Documentation

> **Dự án:** Moldy Market (`com.moldy.moldymarket`)  
> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Package:** `com.moldy.moldymarket.common.ratelimit`

---

## 1. Tổng quan kiến trúc Rate Limiting

Moldy Market triển khai rate limiting phân tán bằng **Bucket4j `8.14.0`** (`bucket4j_jdk17-redis` / Lettuce + Caffeine fallback in-memory) dựa trên thuật toán **Token Bucket (`refillIntervally`)**:

- **Cơ chế chọn store theo cấu hình `app.rate-limit.store`:**
  - `redis` *(mặc định nếu thiếu property, dùng trên `prod`)*: kích hoạt `RedisRateLimitConfig` + `RedisRateLimiter` sử dụng `LettuceBasedProxyManager<byte[]>`. Timeout Redis đặt chặt `300ms` và sử dụng cơ chế **fail-open** (nếu Redis lỗi/timeout chỉ log `ERROR` và cho request đi qua để không làm sập API). Key được băm **SHA-256** (`rl:<POLICY>:<sha256(key)>`) để chống key quá dài và không lưu email rõ vào Redis.
  - `memory` *(dùng trên `application-local.yaml`)*: kích hoạt `InMemoryRateLimiter` lưu `Bucket` trong Caffeine Cache (`expireAfterAccess = 2h`, `maximumSize = 100_000` per policy).
- **Xử lý khi vượt ngưỡng:** Ném `RateLimitExceededException(retryAfterSeconds)` (làm tròn tối thiểu `1s`) để `GlobalExceptionHandler` trả HTTP **`429 Too Many Requests`** kèm header `Retry-After`.

---

## 2. Toàn bộ 13 `RateLimitPolicy` trên `main` (`RateLimitPolicy.java`)

Tất cả policy sử dụng `BandwidthBuilder`: `capacity(n)` + `refillIntervally(n, period)`:

| Policy (`RateLimitPolicy`) | Giới hạn (`capacity / period`) | Key định danh | Nơi gọi trong mã nguồn |
| :--- | :---: | :--- | :--- |
| `LOGIN_PER_IP` | **30** lượt / **5 phút** | `clientIp` | `AuthenticationService.login` |
| `LOGIN_PER_ACCOUNT` | **10** lượt / **15 phút** | `email` (chuẩn hóa) | `AuthenticationService.login` |
| `REGISTER_PER_IP` | **5** lượt / **1 phút** | `clientIp` | `AuthenticationService.register` |
| `OTP_SEND_PER_IP` | **10** lượt / **10 phút** | `clientIp` | `EmailVerificationService`, `PasswordResetService` |
| `OTP_SEND_PER_EMAIL` | **5** lượt / **1 giờ** | `email` (chuẩn hóa) | `EmailVerificationService`, `PasswordResetService` |
| `OTP_VERIFY_PER_IP` | **30** lượt / **5 phút** | `clientIp` | `EmailVerificationService`, `PasswordResetService` |
| `OTP_VERIFY_PER_EMAIL` | **10** lượt / **15 phút** | `email` (chuẩn hóa) | `EmailVerificationService`, `PasswordResetService` |
| `PRODUCT_CREATE` | **10** lượt / **1 phút** | `userId` | `ProductService.create` |
| `SEARCH_PER_IP` | **120** lượt / **1 phút** | `httpServletRequest.getRemoteAddr()` | `ProductController.search` |
| `SUGGEST_PER_IP` | **60** lượt / **1 phút** | `httpServletRequest.getRemoteAddr()` | `ProductController.suggest` |
| `CHAT_SEND` | **60** lượt / **1 phút** | `senderId` (STOMP `Principal`) | `ChatController.sendMessage` |
| `FILE_UPLOAD_START` | **30** lượt / **1 phút** | `ownerId` | `FileController.createUploadUrl` |
| `FILE_UPLOAD_CONFIRM` | **30** lượt / **1 phút** | `ownerId` | `FileController.confirmUpload` |

---

## 3. Chi tiết Cấu hình Redis & Proxy Reverse-Header

- **Cấu hình Redis (`RedisRateLimitConfig`):** Đọc `spring.data.redis.host`, `spring.data.redis.port`, `spring.data.redis.password` tạo `RedisURI` với `timeout = 300ms`, sau đó dựng `Bucket4jLettuce.casBasedBuilder(connection)` với TTL tự động `basedOnTimeForRefillingBucketUpToMax(Duration.ofSeconds(30))`.
- **Reverse Proxy IP (`application-prod.yaml`):** Đặt `server.forward-headers-strategy: native` và `server.tomcat.remoteip.internal-proxies: '${TRUSTED_REVERSE_PROXY_REGEX:127\.0\.0\.1|::1}'` để `HttpServletRequest.getRemoteAddr()` phản ánh đúng IP thật đứng sau Nginx khi chạy trên EC2, đồng thời chặn giả mạo `X-Forwarded-For` từ client ngoài.
- **Lưu ý trong code:** Khối `try/catch` của `RedisRateLimiter.check` chỉ bọc phần gọi Redis `proxyManager.getProxy(...)`, còn câu lệnh `if (!probe.isConsumed()) throw new RateLimitExceededException(...)` nằm **ngoài `try/catch`** nhằm đảm bảo lỗi HTTP 429 không bị nhánh fail-open nuốt mất.
