# Moldy Market — System Design: High Level

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`Moldy-Market` `d262df2`, `Moldy-Market-User-Frontend` `219d415`, `Moldy-Market-Admin-Frontend` `b7b897f`)
> **Kiến trúc:** Modular Monolith (Spring Boot `4.1.0`) + Transactional Outbox / SQS / AWS Lambda + Hai SPA React 19 độc lập.

---

## 1. Tổng quan kiến trúc

Moldy Market được triển khai theo kiến trúc **Modular Monolith** trên một Spring Boot application duy nhất (`com.moldy.moldymarket`), tách ranh giới nghiệp vụ thành **31 packages** giao tiếp nội bộ qua Spring Domain Events (`ApplicationEventPublisher`, `@TransactionalEventListener`), kết hợp cơ chế **Transactional Outbox → AWS SQS → AWS Lambda** cho tác vụ gửi email bất đồng bộ.

### Nguyên tắc kiến trúc thực tế

- **Một backend thống nhất, bảo mật tại tầng ứng dụng:** Thay cho `Spring Cloud Gateway` trong dự thảo ban đầu, JWT validation (`JwtAuthenticationFilter`), phân quyền method (`@EnableMethodSecurity` + `@PreAuthorize`), CORS (`SecurityConfig`) và Rate Limiting (**Bucket4j + Redis 7 trên prod / In-memory trên local**) nằm trực tiếp trong Spring Boot.
- **Ký quỹ nhất quán theo `OrderFunds`:** Tiền thu được từ SePay webhook hoặc Admin xác nhận thu COD đều ghi vào sổ `order_funds` trạng thái `HELD`, tự động hoàn tất sau 72h giao hàng (`OrderCompletionScheduler`), tự giải ngân cho seller sau 7 ngày đổi trả (`OrderFundsScheduler`), hoặc hoàn tự động về ví buyer khi Admin duyệt tranh chấp (`OrderFundsService`).
- **Tách dữ liệu nặng & email bất đồng bộ:** Ảnh/tài liệu lưu trên **Amazon S3** (hoặc **SeaweedFS `s3-local`** ở local) thông qua presigned URL 5 phút; In-app Notification lưu trong bảng PostgreSQL `notifications` (đồng bộ `BEFORE_COMMIT` để đảm bảo ACID); Email gửi qua **PostgreSQL `notification_outbox` → SQS → `notification-lambda` → Brevo**.

---

## 2. Sơ đồ kiến trúc

![HLD](../images/System_Design_High_Level.drawio.png)

*(Ghi chú: Sơ đồ PNG tĩnh giữ từ thiết kế giai đoạn đầu; kiến trúc thực tế bỏ Spring Cloud Gateway & React Native Mobile, đồng thời chuyển In-app Notification về PostgreSQL và bổ sung Redis + Bucket4j + Outbox/Brevo — chi tiết xem [`TONG-HOP-THAY-DOI-SO-VOI-THIET-KE-BAN-DAU.md`](../TONG-HOP-THAY-DOI-SO-VOI-THIET-KE-BAN-DAU.md)).*

```mermaid
flowchart LR
  UserFE["User Web App<br/>(React 19 + Vite, :5173)"] -->|"HTTPS REST + WSS /chat"| API["Spring Boot 4.1.0<br/>Modular Monolith (:8080)"]
  AdminFE["Admin Portal<br/>(React 19 + Vite, :5174)"] -->|"HTTPS REST"| API
  SePay["SePay Bank Webhook<br/>(HMAC / Apikey)"] -->|"POST webhook"| API

  API -->|"JPA / JDBC"| PG[("PostgreSQL 16<br/>52+ tables & Outbox")]
  API -->|"Bucket4j"| Redis[("Redis 7")]
  API -->|"Presigned URL + Content Check"| S3["Amazon S3 / SeaweedFS"]

  PG -->|"OutboxPublisher (SKIP LOCKED)"| SQS["Amazon SQS"]
  SQS --> Lambda["AWS Lambda<br/>notification-lambda"]
  Lambda --> Brevo["Brevo Email API"]
  Lambda --> DDB[("DynamoDB<br/>(Lambda history sync)")]
```

---

## 3. Thành phần cốt lõi

### Client Layer

| Client | Công nghệ thực tế | Đối tượng sử dụng |
| :--- | :--- | :--- |
| **User Frontend** | React `19.3.1`, Vite `8.3.5`, Tailwind CSS `4`, TanStack Query, STOMP/SockJS | Khách, Người mua, Người bán cá nhân, Chủ/Nhân viên gian hàng, Thẩm định viên (`21` feature modules) |
| **Admin Frontend** | React `19.3.1`, Vite `8.3.5`, Tailwind CSS `4`, TanStack Query | Quản trị viên (`ADMIN`) tại origin/port riêng, cookie `moldy_admin_refresh` độc lập (`15` feature modules) |

### Application Layer (`com.moldy.moldymarket`)

- **Security & Edge:** `JwtAuthenticationFilter` (HS256, TTL 15p), `CustomUserDetailsService` (nạp Role + Permission `FULL`/`CONDITIONAL` + quyền `StoreStaff` khi shop `ACTIVE`), `RateLimiter` (`RedisRateLimiter` / `InMemoryRateLimiter` cho 13 `RateLimitPolicy`), `SecurityConfig` (CORS `allowCredentials=true` với `X-Moldy-Auth` & `Retry-After`).
- **WebSocket Realtime:** Endpoint `/chat` (SockJS + STOMP), `StompAuthInterceptor` kiểm tra JWT ở `CONNECT` / `SEND` / `SUBSCRIBE`, đẩy tin nhắn tới `/user/queue/messages`, `/user/queue/chat-reads`, `/user/queue/errors`.
- **Background Schedulers (7 job):** `CheckoutExpirationScheduler` (60s), `OrderCompletionScheduler` (60s — auto complete sau 72h), `OrderFundsScheduler` (60s — release sau 7 ngày `returnDeadline`), `OfferExpirationScheduler` (10m), `OutboxPublisher` (5s), `UserLockExpirationScheduler` (60s), `S3FileCleanupJob` (1h, tắt mặc định).

### Data & Async Layer

| Storage / Service | Dữ liệu thực tế | Vai trò |
| :--- | :--- | :--- |
| **PostgreSQL 16** | Toàn bộ dữ liệu nghiệp vụ, `notifications`, `notification_outbox`, `order_funds`, `catalog_variants`, `catalog_price_observations`, `admin_audit_entries`, `product_reports` | ACID transactions, Pessimistic Locking (`SELECT FOR UPDATE`), Full-Text Search |
| **Redis 7** | Bộ đếm Bucket4j theo IP / account / email (`prod`) | Distributed rate limiting |
| **Amazon S3 / SeaweedFS** | Ảnh sản phẩm, avatar, bằng chứng tranh chấp, tài liệu/báo cáo thẩm định (`stored_files`) | Object storage, validate magic byte PDF/JPEG/PNG/WEBP |
| **SQS + Lambda + Brevo** | Payload `NotificationEvent` từ `notification_outbox` + Mailpit local cho OTP | Gửi email thông báo & OTP bất đồng bộ không khóa transaction |

---

## 4. Phân rã Module (`com.moldy.moldymarket` — 31 packages + `shared/` + `notification-lambda/`)

```text
com.moldy.moldymarket/
├── user/ | role/ | userrole/ | permission/ | security/  # Auth (JWT/Cookie/OTP), Reset pass, RBAC, User lock
├── store/                  # Gian hàng, Nhân viên gian hàng (max 10), StoreAccessGuard, SellerAvailabilityGuard
├── category/ | catalog/    # Cây danh mục 2 cấp, Catalog biến thể & quan sát giá thị trường Chợ Tốt
├── product/                # CRUD sản phẩm, Full-Text Search, Reservation 15p, ProductReport moderation
├── pricing/                # ReferencePrice CRUD (hỗ trợ Appraiser; phần AutoPricing đã hủy bỏ, chờ dọn code)
├── appraiser/ | appraisal/ | commission/ # Hồ sơ Appraiser, 6-step Appraisal workflow, Hoa hồng 70/75%
├── offer/                  # Đàm phán giá (75%-100%, 3 lượt, TTL 24h) & OfferExpirationScheduler
├── chat/                   # Conversation, Message, OfferChatEventListener, ChatAccessPolicy, STOMP /chat
├── cart/                   # Giỏ hàng single-unit (qty = 1), chặn tự mua CART_001
├── order/                  # CheckoutGroup (15p hold), Order (Buyer/Store/Admin), OrderFunds & Schedulers
├── payment/                # Payment & PaymentTransaction, SePay webhook (HMAC + Apikey), QR banking
├── dispute/                # DisputeRequest (tạo, hủy, mở lại, Admin duyệt hoàn tiền / bác bỏ)
├── wallet/                 # Wallet, WalletTransaction ledger, Withdrawal, EscrowHold
├── voucher/                # Platform & Shop Vouchers, reserved_quantity, voucher_redemptions (1 lần/user)
├── review/ | wishlist/     # Đánh giá gian hàng & phản hồi, Danh sách yêu thích
├── analytics/              # AdminAnalytics (/admin/analytics/overview), SellerAnalytics, Buyer price-history
├── notification/           # NotificationEntity (PostgreSQL), NotificationEventListener, OutboxService/Publisher
├── adminaudit/             # AdminAuditEntry & AdminAuditController (/api/v1/admin/audit)
├── refund/                 # Refund entity stub (giữ chỗ mở rộng)
├── common/                 # ApiResponse, PagedResponse, ErrorCode, GlobalExceptionHandler, ratelimit, storage
├── config/                 # SecurityConfig, PaginationConfig, RoleInitializer, PermissionInitializer, CurrentUser
└── controller/ | infrastructure/
```

### Giao tiếp hướng sự kiện (`ApplicationEventPublisher`)
- `OrderCreatedEvent`, `PaymentCompletedEvent`, `OfferEvent`, `DisputeStatusChangedEvent`, `AppraisalReportSubmittedEvent`, `WithdrawalChangedEvent`, `UserAccountStatusChangedEvent`:
  - `PaymentCompletedEventListener`: đồng bộ xác nhận đơn, khóa sản phẩm sang `SOLD`, xóa item khỏi giỏ trong cùng transaction.
  - `NotificationEventListener` (`BEFORE_COMMIT`): ghi PostgreSQL `notifications` và enqueue vào `notification_outbox`.
  - `OfferChatEventListener` (`AFTER_COMMIT`): tạo/cập nhật Offer Card trong hội thoại chat và push qua STOMP.

---

## 5. Ngăn xếp công nghệ tổng hợp

| Lớp | Backend | User Frontend | Admin Frontend |
| :--- | :--- | :--- | :--- |
| **Ngôn ngữ / Runtime** | Java 17 (JDK 23), Spring Boot `4.1.0` | JS (ESM + JSDoc), Node `>=22`, React `19.3.1` | JS (ESM + JSDoc), Node `>=22`, React `19.3.1` |
| **Build / Package** | Maven Wrapper (`pom.xml`, `shared`, `notification-lambda`) | Vite `8.3.5`, Tailwind `4.3.4` | Vite `8.3.5`, Tailwind `4.3.4` |
| **State / Query / Form** | JPA/Hibernate, MapStruct `1.6.3`, Lombok `1.18.36` | TanStack Query `5`, React Router `7`, Zod `4`, Zustand `5` | TanStack Query `5`, React Router `7`, Zod `4`, Zustand `5` |
| **Realtime / HTTP** | Spring WebSocket STOMP + SockJS | Axios `1.21`, `@stomp/stompjs`, `sockjs-client` | Axios `1.21` |
| **Kiểm thử** | JUnit 5, Mockito, Testcontainers (71 files) | Vitest `5.1`, RTL (`97` files / `619` tests) | Vitest `5.1`, RTL (`30` files / `130` tests) |
