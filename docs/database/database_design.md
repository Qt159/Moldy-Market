# Moldy Market — Database Design Document

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)
> **Phạm vi lưu trữ:** **48 JPA `@Entity`** + **8 bảng `@ElementCollection`** + **4 bảng SQL/JDBC thuần** trong **PostgreSQL `16`** · Object Storage qua **Amazon S3 / SeaweedFS (`s3-local`)** · Cache/Rate-limit qua **Redis `7`** · Worker `notification-lambda` có tích hợp **DynamoDB** tùy chọn khi triển khai AWS.

---

## 1. Kiến trúc lưu trữ dữ liệu tổng thể

| Thành phần | Công nghệ | Dữ liệu & Vai trò |
| :--- | :--- | :--- |
| **Primary RDBMS** | **PostgreSQL 16** | Toàn bộ dữ liệu nghiệp vụ, tài chính (`order_funds`, `wallet`, `escrow_holds`, `withdrawal`), RBAC, tìm kiếm FTS, in-app `notifications`, transactional outbox (`notification_outbox`), `catalog_variants`, `catalog_price_observations`, `voucher_redemptions`, `admin_audit_entries`, `product_reports`. |
| **Object Storage** | **Amazon S3** / **SeaweedFS 4.22** (`local-s3`) | Lưu ảnh sản phẩm, ảnh đại diện, bằng chứng tranh chấp, tài liệu/báo cáo thẩm định. DB chỉ lưu object key và metadata tại `stored_files`. |
| **Rate Limit Store** | **Redis 7** (`prod`) / Memory (`local`) | Token bucket Bucket4j cho 13 `RateLimitPolicy`. |
| **Notification Sync (Lambda)** | **AWS DynamoDB** *(tùy chọn trong `notification-lambda`)* | In-app UI đọc từ **PostgreSQL `notifications`**; `DynamoDbService` chỉ được `notification-lambda` gọi khi chạy luồng AWS SQS. |

---

## 2. Danh mục toàn bộ bảng trong PostgreSQL (`main` `d262df2`)

### 2.1 Nhóm Identity, RBAC & Admin Audit (9 bảng JPA)
1. `users` (`User`) — tài khoản, trạng thái, thông tin ngân hàng, khóa tài khoản (`locked_until`).
2. `user_status_history` (`UserStatusHistory`) — lịch sử chuyển trạng thái & thời hạn khóa.
3. `refresh_tokens` (`RefreshToken`) — SHA-256 `token_hash`, chuỗi rotation `replaced_by_token_hash`, `revoked`, `expires_at`.
4. `email_verification_otps` (`EmailVerificationOtp`) — OTP 6 chữ số (hash), `expires_at`, `sent_at`, `failed_attempts`.
5. `roles` (`Role`) — 5 role: `USER`, `APPRAISER`, `STAFF`, `ADMIN`, `OWNER`.
6. `permissions` (`Permission`) — 37 mã quyền (`PermissionConstants`).
7. `role_permissions` (`RolePermission`) — mapping role ↔ permission kèm `grant_type` (`FULL`, `CONDITIONAL`).
8. `user_roles` (`UserRole`) — liên kết `user_id`, `role_id`, `store_id` (nullable).
9. `admin_audit_entries` (`AdminAuditEntry`) — nhật ký 11 hành động kiểm toán (`Action` enum).

### 2.2 Nhóm Store, Catalog, Product, Pricing & Wishlist (10 bảng JPA + 2 SQL + 1 collection)
10. `stores` (`Store`) — gian hàng của Owner, `blocked_by_owner_lock`, `appraisal_rejections`, `appraisal_cooldown_until`.
11. `store_staff` (`StoreStaff`) + `store_staff_permissions` — nhân viên shop và tập quyền ủy quyền.
12. `categories` (`Category`) — cây danh mục 2 cấp (`parent_id`, `level` 1/2, unique `(parent_id, name)`).
13. `catalog_variants` *(SQL `20261205-iphone-catalog.sql`)* — biến thể chuẩn (`variant_key`, `category_id`, `brand`, `model`, `storage`).
14. `catalog_price_observations` *(SQL `20261205-iphone-catalog.sql`)* — quan sát giá thị trường Chợ Tốt theo `(source, source_listing_id, observed_at)`.
15. `products` (`Product`) + `product_media_files` — tin đăng, `verified_appraiser_id`, `catalog_variant_key`, `allow_offer`, `reserved_checkout_id`, `title_search`, `search_text`.
16. `product_reports` (`ProductReport`) — báo cáo tin đăng vi phạm.
17. `pricing_requests` (`PricingRequestEntity`) *(Deprecated — tính năng Auto-Pricing đã hủy bỏ, giữ tạm chờ dọn schema/code sau)*.
18. `reference_prices` (`ReferencePriceEntity`) — giá gốc do Admin quản lý (`category_id`, `brand`, `model_name`, `reference_price`, `currency`).
19. `product_price_history` (`ProductPriceHistory`) — lịch sử biến động giá sản phẩm cho Buyer Analytics.
20. `wishlist_items` (`WishlistItem`) — sản phẩm yêu thích `unique(user_id, product_id)`.

### 2.3 Nhóm Appraiser, Thẩm định 6 bước & Hoa hồng (8 bảng JPA + 3 collection)
21. `appraiser_profiles` (`Appraiser`) — hồ sơ, `verification_level` (`UNVERIFIED`/`BASIC`/`ADVANCED`), rating metrics.
22. `appraiser_categories` (`AppraiserCategory`) — chuyên môn theo danh mục.
23. `appraisal_requests` (`AppraisalRequest`) — yêu cầu thẩm định của người bán (`OPEN`, `ASSIGNED`, `IN_PROGRESS`, `COMPLETED`, `CANCELLED`, `EXPIRED`).
24. `appraiser_applications` (`AppraiserApplication`) — đơn ứng tuyển của Appraiser.
25. `appraisal_invitations` (`AppraisalInvitation`) — lời mời trực tiếp từ Seller.
26. `appraisal_assignments` (`AppraisalAssignment`) — nhiệm vụ thẩm định chính thức (`source_type`: `SELLER_INVITATION`, `APPRAISER_APPLICATION`, `DIRECT_CLAIM`; `conversation_id`, `rejection_count`).
27. `appraisal_reports` (`AppraisalReport`) + `appraisal_report_images`, `appraisal_report_documents`, `appraisal_report_media_files` — báo cáo giá & tình trạng theo từng revision.
28. `appraisal_reviews` (`AppraisalReview`) — đánh giá 5 tiêu chí (`rating`, `accuracy_score`, `professionalism_score`, `communication_score`, `timeliness_score`, `recommend`).
29. `appraiser_commissions` (`AppraiserCommission`) — chia hoa hồng 70/30 (`BASIC`) hoặc 75/25 (`ADVANCED`).

### 2.4 Nhóm Offer, Chat & Notification (5 bảng JPA + 1 SQL)
30. `offers` (`Offer`) — đàm phán giá (`side`, `status`, `negotiation_id`, `previous_offer_id`, `note`, `round_number`, `checkout_group_id`, `accepted_expires_at`).
31. `conversation` (`Conversation`) — hội thoại 1-1 kèm con trỏ đã đọc `last_read_message_id_participant1/2`.
32. `message` (`Message`) — tin nhắn `TEXT` hỗ trợ gắn `attached_product_id`, `offer_id`, `attachment_url`.
33. `notifications` (`NotificationEntity`) — hộp thư thông báo in-app trong PostgreSQL.
34. `notification_outbox` *(SQL JDBC tại `OutboxRepository`)* — hàng đợi JSONB outbox gửi SQS (`PENDING`, `PROCESSING`, `PUBLISHED`, `FAILED`).

### 2.5 Nhóm Cart, Checkout, Order, Payment, Wallet, Dispute, Voucher, Review & Storage (16 bảng JPA + 1 SQL + 2 collection)
35. `carts` (`Cart`) & `cart_items` (`CartItem`) — giỏ hàng single-unit `quantity = 1`.
36. `checkout_groups` (`CheckoutGroup`) — phiên đặt hàng gom đa gian hàng, `voucher_id`, `discount_amount`, `expired_at`.
37. `orders` (`Order`), `order_items` (`OrderItem`), `order_status_history` (`OrderStatusHistory`) — đơn hàng tách theo gian hàng (`order_code`, `return_deadline`).
38. `order_funds` (`OrderFunds`) — sổ ký quỹ từng đơn (`buyer_paid_amount`, `seller_payout_amount`, `state`: `HELD`/`CAPTURED`/`REFUNDED`).
39. `payments` (`Payment`) & `payment_transactions` (`PaymentTransaction`) — QR SePay, `payment_code`, `raw_payload` JSONB, `unique(provider, external_id)`.
40. `vouchers` (`Voucher`) & `voucher_redemptions` *(SQL `20261206-voucher-redemptions.sql`)* — `issuer` (`PLATFORM`/`STORE`), `reserved_quantity`, khóa cứng 1 lượt dùng theo `(voucher_id, user_id)`.
41. `store_reviews` (`StoreReview`) — đánh giá gian hàng theo `order_id` + `seller_reply`.
42. `wallet` (`Wallet`), `wallet_transaction` (`WalletTransaction`), `withdrawal` (`Withdrawal`), `escrow_holds` (`EscrowHold`) — sổ cái ví, rút tiền (`idempotency_key`, `@Version`), escrow holds.
43. `dispute_requests` (`DisputeRequest`) + `dispute_images`, `dispute_media_files` — khiếu nại theo `order_id`.
44. `stored_files` (`StoredFile`) — metadata file S3, vòng đời `PENDING → AVAILABLE / REJECTED → DELETE_PENDING → DELETED` kèm lease cleanup.

---

## 3. Chi tiết các bảng trọng tâm (đối chiếu từ `@Entity` & `deploy/sql/`)

### 3.1 `users` & `user_status_history`

| Cột (`users`) | Kiểu | Ràng buộc | Mô tả |
| :--- | :--- | :--- | :--- |
| `id` | `UUID` | PK | Định danh user |
| `email` | `VARCHAR(255)` | UNIQUE, NOT NULL | Email đăng nhập |
| `phone` | `VARCHAR(30)` | NULL | Số điện thoại (kiểm tra trùng ở service) |
| `password_hash` | `VARCHAR(255)` | NULL | Mật khẩu hash BCrypt |
| `google_id` | `VARCHAR(255)` | UNIQUE, NULL | Cột dự phòng OAuth |
| `full_name` | `VARCHAR(150)` | NOT NULL | Họ tên |
| `avatar_url`, `avatar_file_id` | `VARCHAR(1000)`, `UUID` | NULL | URL xem avatar & liên kết `stored_files` |
| `address` | `VARCHAR(500)` | NULL | Địa chỉ giao hàng |
| `trust_points` | `INTEGER` | NOT NULL DEFAULT 0 | Điểm tín nhiệm |
| `status` | `VARCHAR(30)` | NOT NULL | `ACTIVE`, `LOCKED`, `PENDING_VERIFICATION` |
| `bank_name`, `bank_account_number` | `VARCHAR(150)`, `VARCHAR(100)` | NULL | Thông tin ngân hàng |
| `locked_at`, `lock_reason`, `locked_by`, `locked_until` | `TIMESTAMPTZ`, `VARCHAR`, `UUID`, `TIMESTAMPTZ` | NULL | Thông tin khóa tài khoản (vĩnh viễn nếu `locked_until IS NULL`) |
| `created_at`, `updated_at` | `TIMESTAMPTZ` | NOT NULL | Dấu thời gian |

### 3.2 `products` & `catalog_*` & `product_reports`

- **`products`:** `id` (UUID PK), `seller_id`, `store_id` (NULL = cá nhân), `category_id` (FK cấp 2), `catalog_variant_key` (`VARCHAR(120)`, FK kép `(category_id, catalog_variant_key)` tới `catalog_variants`), `title` (`150`), `description` (`2000`), `price` (`NUMERIC(14,2)`), `verified_appraiser_id`, `condition` (`NEW`, `LIKE_NEW`, `USED`, `DAMAGED`), `status` (`ACTIVE`, `HIDDEN`, `SOLD`, `DELETED`, `REMOVED`, `PENDING_APPRAISAL`), `pricing_strategy` (`SELLER_SET`, `APPRAISER`; hằng `AUTO_PRICING` trong enum không còn dùng), `images` (`JSONB`), `attributes` (`JSONB`), `title_search`, `search_text`, `reserved_checkout_id`, `reservation_expires_at`, `allow_offer` (`BOOLEAN NOT NULL DEFAULT TRUE`), `removal_reason`, `removed_by`, `removed_at`, `version` (`@Version`), `created_at`, `updated_at`.
- **`product_reports`:** `id`, `product_id`, `product_title`, `reporter_id`, `reason` (`MISLEADING`, `PROHIBITED`, `SPAM`, `OTHER`), `detail`, `status` (`PENDING`, `DISMISSED`, `REMOVED`), `created_at`, `resolved_at`, `resolution`. Unique partial index `(product_id, reporter_id) WHERE status = 'PENDING'`.
- **`catalog_variants` & `catalog_price_observations`:** xem chi tiết DDL trong [`deploy/sql/20261205-iphone-catalog.sql`](../../deploy/sql/20261205-iphone-catalog.sql).

### 3.3 `checkout_groups`, `orders`, `order_funds`, `payments` & `payment_transactions`

- **`checkout_groups`:** `id`, `buyer_id`, `total_amount`, `platform_discount`, `discount_amount`, `voucher_id`, `voucher_code`, `status` (`CheckoutGroupStatus` ordinal: `PENDING_PAYMENT`, `PAID`, `CANCELLED`, `EXPIRED`, `PAY_ON_DELIVERY`), `expired_at`.
- **`orders`:** `id`, `order_code` (UNIQUE, `VARCHAR(10)`), `buyer_id`, `seller_id`, `checkout_group_id` (FK), `store_id`, `order_status` (`PENDING_PAYMENT`, `CONFIRMED`, `SHIPPING`, `DELIVERED`, `COMPLETED`, `CANCELLED`, `EXPIRED`, `DISPUTED`, `REFUNDED`, `PENDING_CONFIRMED`), `shipping_fee`, `shop_discount`, `platform_discount`, `total_amount`, `receiver_name`, `receiver_phone`, `shipping_address`, `note`, `cancel_reason`, `return_deadline` (`completed_at + 7 days`), các mốc `paid_at`, `expired_at`, `confirmed_at`, `shipped_at`, `delivered_at`, `completed_at`, `cancelled_at`, `version`.
- **`order_funds`:** `order_id` (PK, FK → `orders.id`), `buyer_paid_amount`, `seller_payout_amount` (`<= buyer_paid_amount`), `state` (`HELD`, `CAPTURED`, `REFUNDED`), `recorded_at`, `settled_at`.
- **`payments` & `payment_transactions`:** `payments` gắn 1-1 theo `checkout_group_id` với `method` (`COD`, `ONLINE_BANKING`), `payment_code` (UNIQUE, `MMxxxxxxxx`), `qr_bank_url`, `status` (`PENDING`, `PROCESSING`, `SUCCESSFUL`, `FAILED`), `version`. `payment_transactions` lưu `provider`, `external_id` (`uq_provider_ref`), `gateway`, `account_number`, `transfer_type` (`IN`/`OUT`), `transfer_amount`, `match_status` (`MATCHED`, `UNMATCHED`, `AMOUNT_MISMATCH`, `LATE`, `DUPLICATE`, `IGNORED`), `raw_payload` JSONB.

### 3.4 `wallet`, `wallet_transaction`, `withdrawal` & `dispute_requests`

- **`wallet`:** `id` (`BIGSERIAL` PK), `user_id`, `available_balance`, `held_balance`, `pending_withdraw_balance`, `status` (`ACTIVE`, `FROZEN`, `CLOSED`), `version`.
- **`wallet_transaction`:** `id`, `wallet_id`, `transaction_type` (`HOLD`, `CAPTURE`, `RELEASE`, `FEE`, `WITHDRAWAL_HOLD`, `WITHDRAWAL_DONE`, `WITHDRAWAL_REVERSE`, `ADJUSTMENT`, `REFUND`), `amount`, `available_balance_after`, `held_balance_after`, `reference_type`, `reference_id`, `idempotency_key` (UNIQUE), `description`, `created_at`.
- **`withdrawal`:** `id`, `wallet_id`, `amount`, `bank_name`, `bank_account_number`, `bank_account_holder`, `status` (`REQUESTED`, `PROCESSING`, `COMPLETED`, `FAILED`, `REJECTED`, `CANCELLED`), `idempotency_key` (`uq_withdrawal_wallet_idempotency(wallet_id, idempotency_key)`), `version`, `rejecttion_reason` *(tên cột SQL theo entity)*, `requested_at`, `processed_at`.
- **`dispute_requests`:** `id`, `buyer_id`, `seller_id`, `order_id` (`uq_dispute_order`), `reason` (`ITEM_NOT_RECEIVED`, `NOT_AS_DESCRIBED`, `DAMAGED`, `WRONG_ITEM`, `OTHER`), `description`, `status` (`OPEN`, `PENDING_APPROVAL`, `APPROVED`, `REJECTED`, `CANCELLED`), `reviewed_by`, `reviewed_at`, `decision_note`, `version` (+ `dispute_images`, `dispute_media_files`).

### 3.5 `offers`, `conversation`, `message`, `notifications`, `notification_outbox`

- **`offers`:** `id`, `product_id`, `buyer_id`, `seller_id`, `store_id`, `original_price`, `price`, `side` (`BUYER`/`SELLER`), `status` (`PENDING`, `ACCEPTED`, `REJECTED`, `CANCELLED`, `EXPIRED`, `SUPERSEDED`), `negotiation_id`, `previous_offer_id`, `expires_at`, `accepted_expires_at`, `checkout_group_id`, `close_reason`, `note` (300), `round_number` (`DEFAULT 1`), `version`.
- **`conversation` & `message`:** `conversation` có `product_id`, `participant1_id`, `participant2_id`, `status` (`ACTIVE`/`CLOSED`), `last_message_at`, `last_read_at_participant1/2`, `last_read_message_id_participant1/2`. `message` có `id` (`IDENTITY`), `conversation_id`, `sender_id`, `type` (`TEXT`/`IMAGE`/`FILE`), `content`, `attached_product_id`, `offer_id`, `attachment_url`, `sent_at`.
- **`notifications` (PostgreSQL):** `id` (UUID PK), `user_id`, `type`, `title`, `content`, `reference_type`, `reference_id`, `is_read`, `created_at`, `read_at`, `deleted_at`.
- **`notification_outbox`:** `id`, `event_id` (UNIQUE), `notification_id`, `aggregate_type`, `aggregate_id`, `event_type`, `payload` (`JSONB`), `status` (`PENDING`, `PROCESSING`, `PUBLISHED`, `FAILED`), `retry_count`, `next_attempt_at`, `lock_token`, `locked_until`, `last_error`, `published_at`, `created_at`, `updated_at`.

---

## 4. Quản trị Schema & Script SQL

- `application-local.yaml`: `spring.jpa.hibernate.ddl-auto: update`.
- `application-prod.yaml`: `spring.jpa.hibernate.ddl-auto: validate` + `spring.sql.init.mode: never`.
- Chưa cấu hình Flyway/Liquibase; toàn bộ thay đổi production gần nhất nằm tại [`deploy/sql/`](../../deploy/sql/) (9 scripts `20261204-*` đến `20261207-*`) và quy trình áp dụng xem tại [`production-database-migration-plan.md`](../production-database-migration-plan.md).

*(Lưu ý sơ đồ ảnh tĩnh [`../images/ERD.png`](../images/ERD.png) và [`../images/DbArchitecture.drawio.png`](../images/DbArchitecture.drawio.png) phản ánh thiết kế 20 bảng giai đoạn đầu trước khi mở rộng lên 48 entity + `order_funds`/`catalog_*`/`product_reports`.)*
