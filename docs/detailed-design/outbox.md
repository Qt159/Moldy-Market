# Transactional Outbox (`notification_outbox`) — Detailed Design

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Packages:** `com.moldy.moldymarket.notification.outbox`, `OutboxPublisher`, `OutboxService`, `OutboxRepository`, `OutboxSchedulingConfiguration`, `NotificationProductionConfiguration`

---

## 1. Tổng quan & Mục đích

`notification_outbox` giải quyết bài toán **dual-write** giữa PostgreSQL và AWS SQS: domain events (`PaymentCompleted`, `DisputeStatusChanged`, `WithdrawalChanged`, `UserAccountStatusChanged`, `OrderCreated`, `AppraisalReportSubmitted`, `OfferEvent`) được chuyển đổi trong `NotificationEventListener` (`BEFORE_COMMIT`) để vừa lưu thông báo in-app (`notifications`), vừa ghi dòng outbox (`notification_outbox`) trong **cùng 1 PostgreSQL transaction**.

Nếu `notifications.outbox.enabled=true`, `OutboxPublisher` chạy định kỳ nền để đẩy event từ `notification_outbox` lên AWS SQS, từ đó `notification-lambda` gọi **Brevo API** gửi email và theo dõi idempotency trên DynamoDB.

---

## 2. Cấu hình & Bắt buộc ở Production

### 2.1 Profile Guard (`NotificationProductionConfiguration`)
- Trên profile **`prod`**, bean `NotificationProductionConfiguration` chạy `@PostConstruct requireOutboxEnabled()`: nếu `notifications.outbox.enabled` khác `true`, ứng dụng **từ chối khởi động** (`IllegalStateException("Notification outbox must be enabled in the prod profile")`).
- Trên profile **`local`** (`application-local.yaml`), mặc định đặt `notifications.outbox.enabled: false` để lập trình viên chạy offline không cần SQS thật.

### 2.2 Tham số cấu hình (`application.yaml` & `application-prod.yaml`)

| Property | Env Override | Giá trị mặc định | Ràng buộc validation (`OutboxPublisher`) |
| :--- | :--- | :---: | :--- |
| `notifications.outbox.enabled` | `NOTIFICATIONS_OUTBOX_ENABLED` | `false` (`local`) / bắt buộc (`prod`) | `true` mới bật bean `OutboxPublisher` |
| `outbox.publisher.batch-size` | `OUTBOX_BATCH_SIZE` | `20` | `1 <= batchSize <= 100` |
| `outbox.publisher.max-retries` | `OUTBOX_MAX_RETRIES` | `12` | `maxRetries >= 1` |
| `outbox.publisher.initial-retry-delay` | `OUTBOX_INITIAL_RETRY_DELAY` | `5s` | `>= 1s` |
| `outbox.publisher.max-retry-delay` | `OUTBOX_MAX_RETRY_DELAY` | `1h` | `>= initialRetryDelay` |
| `outbox.publisher.claim-lease` | `OUTBOX_CLAIM_LEASE` | `2m` | `>= 1s` |
| `outbox.publisher.interval` | `OUTBOX_INTERVAL` | `5s` | Dùng cho `@Scheduled(fixedDelayString = ...)` |

---

## 3. Cơ chế Claim, Retry & Lease (`OutboxPublisher` + `OutboxRepository`)

1. **Claim an toàn đa instance:** `OutboxPublisher.publishAvailable()` sinh `UUID token = UUID.randomUUID()` và gọi `repository.claimBatch(batchSize, claimLease, token)` để khóa lô sự kiện đến hạn xử lý với thời hạn thuê (`claimLease` = 2 phút mặc định).
2. **Publish & Mark:**
   - Parse `row.payload()` thành `NotificationEvent` và gọi `NotificationPublisher.publish(event)` gửi tới `${aws.sqs.notification-queue-url}`.
   - Nếu `markPublished(id, claimToken)` thành công → log `Outbox event published`. Nếu claim lease đã hết hạn khiến instance khác nhận lại, log cảnh báo nhưng DynamoDB + `notificationId` idempotency bảo vệ chống gửi trùng.
3. **Exponential Backoff Retry:**
   - Khi gửi SQS lỗi (`SdkException` / `AwsServiceException` / runtime), tính độ trễ `initialDelay * 2^retryCount` (giới hạn trần tại `maxDelay`) và gọi `repository.recordFailure(id, claimToken, maxRetries, delay, safeError)`.
   - Vượt `maxRetries` (12 lần) → ngừng retry tự động và ghi log `ERROR` để operator xử lý.

---

## 4. Lưu ý Schema & Vận hành

- Do `application-prod.yaml` chạy `spring.jpa.hibernate.ddl-auto=validate`, bảng `notification_outbox` phải được khởi tạo sẵn trong schema PostgreSQL RDS trước khi deploy API (xem kế hoạch DDL trong [production-database-migration-plan.md](../production-database-migration-plan.md) và các script trong `deploy/sql/`).
- Chi tiết thông báo và Lambda xem thêm tại [notification.md](./notification.md).
