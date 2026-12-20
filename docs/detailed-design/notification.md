# Notification Module — Detailed Design

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Packages:** `com.moldy.moldymarket.notification`, `com.moldy.shared.notification` (`shared/`), `com.moldy.lambda.notification` (`notification-lambda/`)

---

## 1. Tổng quan kiến trúc

Phân hệ Notification vận hành theo mô hình **PostgreSQL In-App Inbox + Transactional Outbox → SQS → Lambda → Brevo Email**:

1. **In-App Notification (PostgreSQL — `notifications`):**
   - `NotificationEventListener` (`@TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)`) lắng nghe các domain events (`OrderCreatedEvent`, `PaymentCompletedEvent`, `AppraisalReportSubmittedEvent`, `DisputeStatusChangedEvent`, `WithdrawalChangedEvent`, `UserAccountStatusChangedEvent`, `OfferEvent`).
   - `NotificationEventFactory` chuyển domain events thành `NotificationEvent` (với `UUID.nameUUIDFromBytes(...)` xác định trước `eventId` & `notificationId` chống trùng lặp).
   - `NotificationService` lưu trực tiếp `NotificationEntity` vào bảng **`notifications`** trên PostgreSQL ngay trong cùng transaction nghiệp vụ — không phụ thuộc AWS DynamoDB cho UI đọc thông báo.
2. **Email Delivery Bất đồng bộ (Transactional Outbox → AWS SQS → AWS Lambda → Brevo):**
   - Với `notifications.outbox.enabled = true` (bắt buộc ở `prod` bởi `NotificationProductionConfiguration`), `OutboxService.enqueue` ghi bản ghi vào **`notification_outbox`** cùng transaction.
   - `OutboxPublisher` định kỳ mỗi `${outbox.publisher.interval:5s}` claim batch từ `notification_outbox` và đẩy lên **AWS SQS** qua `NotificationPublisher`.
   - **`notification-lambda` (`NotificationHandler`)** đọc batch từ SQS (`SQSBatchResponse` partial batch failure), kiểm tra idempotency trên **DynamoDB (`DYNAMODB_TABLE_NAME`)**, và nếu `event.emailDeliveryEnabled()` gửi email qua **Brevo REST API (`https://api.brevo.com/v3/smtp/email` — `BrevoEmailService`)**.

> **Lưu ý:** SNS Mobile Push và đọc in-app trực tiếp từ DynamoDB API không được sử dụng trên Backend API `main`. Lưu ý email xác minh OTP và quên mật khẩu (`EmailVerificationService`, `PasswordResetService`) gửi qua `BrevoMailSender` / `spring.mail`, tách biệt với luồng `notification_outbox` -> Lambda.

---

## 2. `NotificationType` (`shared/.../NotificationType.java`)

Tất cả **32** giá trị enum được chia sẻ giữa Backend API và `notification-lambda`:

| Nhóm | Các giá trị `NotificationType` |
| :--- | :--- |
| **Order** | `ORDER_CREATED`, `ORDER_PAID`, `ORDER_CONFIRMED`, `ORDER_PREPARING`, `ORDER_SHIPPED`, `ORDER_DELIVERED`, `ORDER_COMPLETED`, `ORDER_CANCELLED` |
| **Payment / Escrow** | `PAYMENT_SUCCEEDED`, `PAYMENT_SUCCESS`, `PAYMENT_FAILED`, `PAYMENT_EXPIRED`, `ESCROW_RELEASED`, `ESCROW_REFUNDED` |
| **Offer** | `OFFER_RECEIVED`, `OFFER_ACCEPTED`, `OFFER_REJECTED`, `OFFER_COUNTERED`, `OFFER_EXPIRED`, `OFFER_CANCELLED` |
| **Appraisal** | `APPRAISAL_REQUESTED`, `APPRAISAL_ASSIGNED`, `APPRAISAL_COMPLETED`, `APPRAISAL_TIMEOUT` |
| **Dispute** | `DISPUTE_OPENED`, `DISPUTE_RESOLVED` |
| **Wallet** | `WITHDRAWAL_STATUS_CHANGED`, `WITHDRAWAL_REQUESTED`, `WITHDRAWAL_SUCCESS`, `WITHDRAWAL_FAILED` |
| **Review & Account** | `REVIEW_RECEIVED`, `ACCOUNT_LOCKED`, `ACCOUNT_UNLOCKED` |

### Nhánh bật `emailDeliveryEnabled = true` trong `NotificationEventFactory`
Hiện tại Backend tạo email flag cho các sự kiện:
- `PaymentCompletedEvent` (`PAYMENT_SUCCEEDED`)
- `DisputeStatusChangedEvent` (`APPROVED` / `REJECTED` → `DISPUTE_RESOLVED` gửi cả Buyer và Seller nếu khác ID)
- `WithdrawalChangedEvent` (`WITHDRAWAL_STATUS_CHANGED`)
- `UserAccountStatusChangedEvent` (`ACCOUNT_LOCKED` kể cả thời hạn `lockedUntil` theo `Asia/Ho_Chi_Minh`, `ACCOUNT_UNLOCKED`)

Các event `OrderCreatedEvent`, `AppraisalReportSubmittedEvent`, `OfferEvent` đánh dấu `emailEnabled = false` (chỉ hiện in-app notification).

---

## 3. REST API Endpoints (`/api/v1/notifications`)

Tất cả endpoint yêu cầu đã đăng nhập (`@AuthenticationPrincipal CustomUserDetails userDetails`) và cô lập dữ liệu theo `userDetails.getUserId().toString()`:

| Method | Path | Params | Response | Mô tả |
| :--- | :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/notifications` | `?limit=20&token=...` (`limit` tự giới hạn `1..50`) | `ApiResponse<NotificationPageResponse>` | Danh sách thông báo phân trang cursor-based. |
| `GET` | `/api/v1/notifications/unread-count` | — | `ApiResponse<Long>` | Đếm số thông báo chưa đọc hiện có. |
| `PATCH` | `/api/v1/notifications/read-all` | — | `204 No Content` | Đánh dấu toàn bộ thông báo của user là đã đọc. |
| `GET` | `/api/v1/notifications/{id}` | — | `ApiResponse<NotificationRecord>` | Chi tiết 1 thông báo của user. |
| `PATCH` | `/api/v1/notifications/{id}/read` | — | `204 No Content` | Đánh dấu đã đọc 1 thông báo. |
| `PATCH` | `/api/v1/notifications/{id}/unread` | — | `204 No Content` | Đánh dấu chưa đọc 1 thông báo. |
| `DELETE` | `/api/v1/notifications/{id}` | — | `204 No Content` | Xóa mềm (soft-delete) 1 thông báo. |
| `PATCH` | `/api/v1/notifications/{id}/restore` | — | `204 No Content` | Khôi phục thông báo đã soft-delete. |

---

## 4. Hành vi `notification-lambda`

- **Handler:** `com.moldy.lambda.notification.NotificationHandler`
- **Biến môi trường Lambda:** `AWS_REGION`, `DYNAMODB_TABLE_NAME` (bắt buộc), `BREVO_API_KEY`, `BREVO_SENDER_EMAIL`, `BREVO_SENDER_NAME`, tùy chọn `BREVO_CONNECT_TIMEOUT_SECONDS` (mặc định `5s`), `BREVO_REQUEST_TIMEOUT_SECONDS` (mặc định `10s`).
- **Xử lý lỗi & DLQ:**
  - `PermanentDeliveryException` (ví dụ thiếu email người nhận, thiếu Brevo API key, lỗi cấu hình vĩnh viễn): ghi nhận trạng thái thất bại vĩnh viễn trên DynamoDB và **không** throw để tránh SQS retry vô ích.
  - `RetryableException` / lỗi mạng: cập nhật trạng thái failed trên DynamoDB và thêm message vào `batchItemFailures` của `SQSBatchResponse` để SQS retry / chuyển DLQ.
