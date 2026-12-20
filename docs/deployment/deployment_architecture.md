# Moldy Market — Kiến trúc triển khai hệ thống

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`, `docker-compose.yml`, `application-prod.yaml`, `deploy/`)

---

## 1. Tổng quan triển khai Production & Local

Hệ thống Moldy Market triển khai theo kiến trúc **Modular Monolith** gồm **2 Frontend tĩnh** (User & Admin) và **1 Backend Spring Boot** kết hợp hạ tầng AWS / Local:

- **Frontend (User & Admin):** Build từ Vite (`VITE_API_BASE_URL` bắt buộc là origin `https://`), deploy tĩnh lên **Amazon S3 + CloudFront**, gán Response Headers Policy từ [`deploy/cloudfront/frontend-security-headers.yaml`](../../deploy/cloudfront/frontend-security-headers.yaml) (CSP, HSTS, `X-Frame-Options: DENY`, `Referrer-Policy`).
- **Backend API & WebSocket:** Đóng gói JAR chạy trên **Amazon EC2** qua `systemd` ([`deploy/moldy-market.service.example`](../../deploy/moldy-market.service.example)) sau **ALB / Reverse Proxy HTTPS** (`TRUSTED_REVERSE_PROXY_REGEX`), mặc định kích hoạt profile **`prod`**.
- **PostgreSQL 16 (Amazon RDS):** Lưu toàn bộ 48 JPA entities + 4 bảng SQL thuần (bao gồm in-app `notifications` và `notification_outbox`), kết nối qua TLS `sslmode=verify-full` + `DB_SSL_ROOT_CERT`, Hibernate `ddl-auto: validate`.
- **Redis 7:** Lưu trạng thái Bucket4j Rate Limiter trên `prod` (`APP_RATE_LIMIT_STORE=redis`, TLS enabled).
- **Amazon S3 / SeaweedFS:** Lưu media/tài liệu người dùng (presigned upload/download TTL 5 phút). Ở môi trường local, `docker-compose.yml` cung cấp profile `local-s3` chạy `chrislusf/seaweedfs:4.22` trên `127.0.0.1:8333`.
- **Async Email Notification (`notification_outbox` → SQS → Lambda → Brevo):** Backend ghi sự kiện vào PostgreSQL `notification_outbox` trong cùng transaction, `OutboxPublisher` đẩy lên **Amazon SQS**, kích hoạt **`notification-lambda`** để gửi email qua **Brevo** (và đồng bộ DynamoDB nếu bật `DYNAMODB_TABLE_NAME`). OTP xác minh/đổi mật khẩu gửi qua Brevo API (`prod`) hoặc Mailpit (`local`).

![Deployment Architecture](../images/MoldyMarket_Deployment_Architecture.drawio.png)

*(Ghi chú: Sơ đồ PNG tĩnh là bản phác thảo ban đầu; trên thực tế, In-app Notification đã chuyển từ DynamoDB về PostgreSQL `notifications`, email dùng **Brevo** thay AWS SES, thêm **Redis 7** cho Rate Limit và chạy EC2 trực tiếp sau ALB/proxy thay vì Spring Cloud Gateway.)*

---

## 2. Ba luồng dữ liệu chính trên môi trường triển khai

### 2.1 Luồng Frontend tĩnh (CloudFront → S3)
`Trình duyệt (User / Admin) → CloudFront (Security Headers Policy + SPA Fallback) → S3 Static Bucket`
- Hai SPA tách biệt hoàn toàn để cô lập cookie `moldy_refresh` vs `moldy_admin_refresh` và bundle JavaScript.
- Lúc `vite build`, `vite.config.js` tự kiểm tra `VITE_API_BASE_URL` phải là HTTPS và nhúng CSP `<meta>` vào `index.html`.

### 2.2 Luồng Backend REST & WebSocket (`/api/**`, `/chat/**`)
`Client → HTTPS / WSS → Reverse Proxy / ALB → EC2 systemd (Spring Boot 4.1.0, :8080) → RDS PostgreSQL + Redis + S3`
- Proxy chuyển tiếp `X-Forwarded-*` (chỉ tin cậy IP khớp `TRUSTED_REVERSE_PROXY_REGEX`).
- CORS cấu hình tường minh qua `CORS_ALLOWED_ORIGINS` (HTTPS origin của User và Admin, `allowCredentials: true`, cho phép `X-Moldy-Auth`).
- STOMP WebSocket mở tại `/chat` (hỗ trợ SockJS và kiểm tra JWT ở `StompAuthInterceptor`).

### 2.3 Luồng Thông báo & Email bất đồng bộ
- **In-app Notification (đồng bộ cùng transaction):** `Service → NotificationEventListener (BEFORE_COMMIT) → PostgreSQL notifications` → Client lấy qua `GET /api/v1/notifications`.
- **Email Notification (Outbox + SQS + Lambda + Brevo):** `NotificationEventListener → PostgreSQL notification_outbox → OutboxPublisher (@Scheduled 5s, FOR UPDATE SKIP LOCKED) → Amazon SQS → AWS Lambda (NotificationHandler) → BrevoEmailService`.

---

## 3. So sánh cấu hình `local` vs `prod`

| Tham số | Profile `local` (`application-local.yaml`) | Profile `prod` (`application-prod.yaml`) |
| :--- | :--- | :--- |
| **PostgreSQL DDL & SSL** | `ddl-auto: update`, cổng `5433` | `ddl-auto: validate`, `sql.init.mode: never`, `sslmode=verify-full` |
| **Rate Limit Store** | `memory` (InMemoryRateLimiter) | `redis` (RedisRateLimiter + SSL `SPRING_DATA_REDIS_SSL_ENABLED=true`) |
| **Swagger / OpenAPI** | Bật (`/swagger-ui.html`, `/v3/api-docs`) | Tắt (`api-docs.enabled=false`, `swagger-ui.enabled=false`) |
| **Email & OTP** | Mailpit SMTP (`localhost:1025`, UI `:8025`) | Brevo SMTP / API (`BREVO_API_KEY`, `MAIL_HOST`) |
| **Object Storage** | SeaweedFS `s3-local` (`127.0.0.1:8333`) hoặc S3 | Amazon S3 bucket thật qua IAM Role / Credentials |
| **Notification Outbox** | Tắt (`notifications.outbox.enabled: false`) | Bật qua env `NOTIFICATIONS_OUTBOX_ENABLED=true` + SQS URL |
| **Storage Cleanup Job** | Tắt mặc định | Bật mặc định (`STORAGE_CLEANUP_ENABLED=true`) |
| **Offer Min / Checkout** | `0.5` (50%), `1` giờ | Mặc định từ `application.yaml`: `0.75` (75%), `24` giờ |

---

## 4. Hạ tầng Local Docker Compose (`docker-compose.yml`)

| Service | Image | Cổng | Mục đích |
| :--- | :--- | :--- | :--- |
| `postgres` | `postgres:16` | `5433 -> 5432` | DB chính (múi giờ `Asia/Ho_Chi_Minh`) |
| `redis` | `redis:7-alpine` | `127.0.0.1:6379` | Rate Limit store |
| `mailpit` | `axllent/mailpit:latest` | `1025` (SMTP), `8025` (Web UI) | Hộp thư test OTP & email |
| `s3-local` *(profile `local-s3`)* | `chrislusf/seaweedfs:4.22` | `127.0.0.1:8333` | S3-compatible server kèm CORS cho `:5173` & `:5174` |

---

## 5. Bảo mật vận hành

- Không nhúng AWS Access Key, `JWT_SECRET`, `BREVO_API_KEY` hay `SEPAY_WEBHOOK_SECRET_KEY`/`SEPAY_WEBHOOK_API_KEY` vào mã nguồn; trên EC2 đọc từ `/etc/moldy-market/moldy.env` (`chmod 0600`).
- Áp dụng SQL migration trong [`deploy/sql/`](../../deploy/sql/) và rà soát schema trước khi bật `prod` (`ddl-auto: validate`).
- Chi tiết quy trình dựng EC2: [`ec2-systemd-deployment.md`](./ec2-systemd-deployment.md) · Checklist trước phát hành: [`PRE-PRODUCTION-CHECKLIST.md`](./PRE-PRODUCTION-CHECKLIST.md) · Kế hoạch DB: [`../production-database-migration-plan.md`](../production-database-migration-plan.md).
