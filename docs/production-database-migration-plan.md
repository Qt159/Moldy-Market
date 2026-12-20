# Production Database Migration Plan

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)

## Trạng thái hiện hành (Verified in Source)

- Backend sử dụng **Spring Boot `4.1.0`**, **PostgreSQL `16`**, **48 JPA `@Entity` classes**, **8 bảng `@ElementCollection`** và **4 bảng SQL/JDBC thuần** (`notification_outbox`, `catalog_variants`, `catalog_price_observations`, `voucher_redemptions`).
- Profile `local` (`application-local.yaml`) chạy `spring.jpa.hibernate.ddl-auto: update` để phát triển nhanh trên Docker Compose.
- Profile `prod` (`application-prod.yaml` — mặc định trong `application.yaml`) cấu hình:
  - `spring.jpa.hibernate.ddl-auto: validate`
  - `spring.sql.init.mode: never`
  - `sslmode=verify-full` kèm `sslrootcert=${DB_SSL_ROOT_CERT}`
- **Chưa cấu hình Flyway hay Liquibase** trong `pom.xml`. Các thay đổi schema production được quản lý tường minh qua 9 script SQL trong [`deploy/sql/`](../deploy/sql/) và chạy thủ công bởi operator trước khi khởi động app.

---

## Kiểm kê các script SQL hiện có (`deploy/sql/`)

| Thứ tự | Script | Nội dung DDL & Rủi ro cần kiểm tra |
| :---: | :--- | :--- |
| 1 | `20261204-product-pending-appraisal.sql` | Cập nhật check constraint `products_status_check` bổ sung `PENDING_APPRAISAL`. |
| 2 | `20261204-product-reports-admin-audit.sql` | Tạo mới `product_reports` (+ unique partial index `status = 'PENDING'`) và `admin_audit_entries`. |
| 3 | `20261204-shop-appraisal-approval.sql` | Thêm `stores.appraisal_rejections`, `stores.appraisal_cooldown_until`, `products.verified_appraiser_id`, và constraint `appraisal_assignments_source_type_check` thêm `DIRECT_CLAIM`. |
| 4 | `20261205-iphone-catalog.sql` | Tạo `catalog_variants`, `catalog_price_observations`, và thêm FK `products(category_id, catalog_variant_key)`. |
| 5 | `20261206-order-funds.sql` | Tạo bảng `order_funds` (`HELD`/`CAPTURED`/`REFUNDED`) và index `idx_orders_settlement_deadline`. |
| 6 | `20261206-product-description-size.sql` | Nới cột `products.description` lên `varchar(2000)`. |
| 7 | `20261206-voucher-redemptions.sql` | Tạo `voucher_redemptions(voucher_id, user_id)` + `checkout_id` UNIQUE và backfill dữ liệu từ `checkout_groups` (ưu tiên đơn đã `PAID` status ordinal `1`). |
| 8 | `20261206-withdrawal-hardening.sql` | Thêm `withdrawal.version` (khóa lạc quan), gỡ unique cũ trên `idempotency_key` đơn lẻ và thay bằng `uq_withdrawal_wallet_idempotency(wallet_id, idempotency_key)`. |
| 9 | `20261207-timed-account-locks.sql` | Thêm `users.locked_until`, `user_status_history.locked_until`, và `stores.{blocked_reason, blocked_at, blocked_by, blocked_by_owner_lock}`. |

> **Lưu ý Outbox & Notification:** Khi bật `NOTIFICATIONS_OUTBOX_ENABLED=true`, đảm bảo DB đích đã có bảng `notifications` (khớp `NotificationEntity`) và bảng **`notification_outbox`** với đầy đủ cột theo `OutboxRepository` (`id`, `event_id` UNIQUE, `notification_id`, `aggregate_type`, `aggregate_id`, `event_type`, `payload jsonb`, `status`, `retry_count`, `next_attempt_at`, `lock_token`, `locked_until`, `last_error`, `published_at`, `created_at`, `updated_at`).

---

## Quyết định về Flyway

- Hiện tại dự án cố tình chưa bật Flyway runner để tránh tự động thực thi migration chưa có baseline đối với DB RDS đã tồn tại từ giai đoạn Hibernate `update`.
- Khi đội ngũ chuyển sang quản lý tự động bằng Flyway trong tương lai:
  1. Tạo bản dump schema-only từ RDS hiện hành + đối chiếu đủ 48 JPA entities + 4 bảng SQL.
  2. Chuyển toàn bộ DDL thành `V1__baseline.sql` và đánh dấu baseline kiểm chứng trên staging trước khi bật runner.

---

## Quy trình rollout an toàn lên Production

1. **Snapshot RDS:** Chụp snapshot DB production và khôi phục sang instance staging cô lập.
2. **Audit schema hiện có:** Export `pg_dump --schema-only`, kiểm tra enum ordinals (`CheckoutGroup.status` lưu ordinal, các enum khác lưu `STRING`), kiểm tra trùng lặp dữ liệu `voucher_redemptions` nếu có checkout cũ trùng mã.
3. **Áp script theo thứ tự:** Chạy 9 script `deploy/sql/20261204..20261207-*.sql` trên staging (mỗi script bọc `BEGIN; SET LOCAL lock_timeout = '5s'; ... COMMIT;`).
4. **Kiểm chứng Hibernate Validate:** Khởi động Backend bản mới trỏ vào staging với `SPRING_PROFILES_ACTIVE=prod` (`ddl-auto: validate`) và xác nhận khởi động không báo `SchemaManagementException`.
5. **Chạy trên Production:** Thực hiện trong change window sau khi xác nhận staging pass 100%, giữ snapshot sẵn sàng quay lui.
