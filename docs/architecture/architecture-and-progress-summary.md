# MoldyMarket — Báo cáo Tổng kết Hệ thống & Quy chuẩn Thiết kế Backend

> **Tài liệu tham khảo đồ án / Kiến trúc kỹ thuật Backend**  
> **Dự án:** MoldyMarket Backend (Spring Boot `4.1.0` / Spring Security / Java `17` target / PostgreSQL `16` / Redis `7`)  
> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2` — 31 packages, 45 controllers, 48 JPA entities, 71 test files)

---

## PHẦN 1. TỔNG HỢP HIỆN TRẠNG CÁC MODULE TRÊN `main` (`d262df2`)

### 1.1 Bảo mật, Xác thực, Email OTP & Rate Limiting
- **JWT & Dual Refresh Cookies (`AuthController`, `JwtService`, `RefreshTokenService`):**
  - Access token HS256 (`15m`, `900000ms`), payload chỉ mang `{ sub, email, tokenType: "ACCESS" }`.
  - Refresh token opaque CSPRNG 64 bytes (`30d`), lưu SHA-256 hash trong `refresh_tokens`, xoay vòng mỗi lần `/refresh` và thu hồi toàn bộ phiên nếu phát hiện reuse (`AUTH_007`).
  - Hỗ trợ **hai cookie HttpOnly tách biệt**: `moldy_refresh` (khi gửi header `X-Moldy-Auth: 1` từ User FE) và `moldy_admin_refresh` (`X-Moldy-Auth: admin` từ Admin FE), `SameSite=${security.cookie.same-site:Lax}`, `Path=/api/v1/auth`, `Secure`.
- **Email OTP & Khôi phục mật khẩu (`PasswordResetController`, `EmailVerificationService`):**
  - `/api/v1/auth/register` → tạo user `PENDING_VERIFICATION`, gán role `USER`, tạo `Wallet` mặc định, gửi OTP 6 số (5 phút, sai tối đa 5 lần).
  - `/verify-email`, `/resend-verification` (giãn cách 60s), `/forgot-password`, `/reset-password`: gửi email qua **Brevo API** (`prod`) hoặc Mailpit SMTP (`local`).
- **CORS & Rate Limit (`SecurityConfig`, `common/ratelimit`):**
  - CORS `/api/**`: `allowedOrigins = ${app.cors.allowed-origins}`, `allowCredentials = true`, `allowedHeaders = [Authorization, Content-Type, Accept, X-Moldy-Auth]`, `exposedHeaders = [Retry-After]`.
  - Bucket4j với **13 `RateLimitPolicy`** (Login IP/account, Register IP, Product Create, Suggest, Search, Chat Send, File Upload Start/Confirm, OTP Send IP/Email, OTP Verify IP/Email); chạy bằng Redis 7 trên `prod` và In-memory trên `local`.

### 1.2 Role, RBAC, User Management & Timed Locks
- **Seeders (`RoleInitializer`, `PermissionInitializer`):**
  - Seed 5 role (`USER`, `APPRAISER`, `STAFF`, `ADMIN`, `OWNER`), tài khoản Admin mặc định, và backfill role `APPRAISER` cho các hồ sơ đã `ACTIVE`.
  - Seed **37 `PermissionConstants`** và mapping `GrantType.FULL` + `GrantType.CONDITIONAL` vào `role_permissions`.
  - `CustomUserDetailsService` nạp động Role (`ROLE_*`), Permission (`FULL` & `CONDITIONAL`) và quyền `StoreStaff` khi gian hàng đang `ACTIVE`.
- **Quản trị User & Khóa có thời hạn (`AdminUserController`, `UserLockExpirationScheduler`):**
  - `GET /api/v1/admin/users` (tìm kiếm keyword, lọc status & role), `GET /{id}`, `GET /{id}/status-history`.
  - `PATCH /api/v1/admin/users/{id}/lock` hỗ trợ `durationMinutes` (tùy chọn); khi khóa chủ shop sẽ tự gọi `StoreService.blockStoreByOwnerLock` (`blockedByOwnerLock = true`) và hủy đơn `PENDING_CONFIRMED` nếu khóa vĩnh viễn; `UserLockExpirationScheduler` (60s) tự mở khóa khi quá `lockedUntil` và tự mở khóa shop liên đới; mọi thao tác ghi vào `AdminAuditEntry`.

### 1.3 Store, Store Staff, Category, Catalog & Product Moderation
- **Store & Staff (`StoreController`, `StoreStaffController`, `StoreAccessGuard`):**
  - Mỗi user tối đa 1 shop (`POST /api/v1/stores`), tự động cấp role `OWNER` gắn `storeId`.
  - Chủ shop thêm/cập nhật quyền/xóa nhân viên (`/api/v1/stores/my-store/staff/**`, tối đa 10 staff/shop, whitelist gồm `PRODUCT_MANAGE_OWN`, `PRODUCT_CREATE`, `APPRAISAL_REQUEST_CREATE`, `ORDER_PROCESS`, `ORDER_CANCEL`, `OFFER_HANDLE`, `CHAT_SEND`, luôn kèm `STORE_WORKSPACE_ACCESS`).
  - Admin xem chi tiết (`GET /api/v1/stores/admin/{storeId}`), chặn/mở chặn (`PUT /api/v1/stores/{id}/status`).
- **Category & Catalog (`CategoryController`, `CatalogController`):**
  - Danh mục 2 cấp; Admin CRUD danh mục.
  - `CatalogController`: `GET /api/v1/catalog/variants?categoryId=...` và `GET /api/v1/catalog/variants/{key}/price-references` trả trung vị giá từ `catalog_price_observations` (nguồn Chợ Tốt 30 ngày, tối thiểu 5 mẫu).
- **Product, Search & Reports (`ProductController`, `ProductSearchService`, `ProductReportController`):**
  - Hỗ trợ `PENDING_APPRAISAL`, `verified_appraiser_id`, `catalogVariantKey`, `allowOffer`, `imageFileIds`, optimistic lock `@Version`, giữ chỗ `reservedCheckoutId` 15 phút.
  - Search & Suggest chuẩn hóa tiếng Việt (`SearchTextNormalizer`), facets, rate-limited.
  - `ProductReportController`: người mua báo cáo tin (`POST /api/v1/product-reports/{productId}`, `/me`), Admin xử lý hàng đợi (`GET /api/v1/admin/product-reports`, `PATCH /{id}` → `DISMISSED` hoặc `REMOVED` đồng bộ gỡ tin + ghi audit).

### 1.4 Cart, CheckoutGroup, Orders, SePay, OrderFunds & Disputes
- **Cart (`CartController`):** Single-unit `quantity = 1`; chặn thêm sản phẩm của chính mình / shop mình (`CART_001`).
- **CheckoutGroup & Order (`CheckoutGroupController`, `OrderController`, `StoreOrderController`, `AdminOrderController`):**
  - Khóa sản phẩm theo thứ tự UUID; hỗ trợ đa shop trong 1 `CheckoutGroup`; `ONLINE_BANKING` giữ chỗ 15p (`CheckoutExpirationScheduler`), `COD` chờ shop xác nhận (`PENDING_CONFIRMED → CONFIRMED`).
  - `StoreOrderController`: `GET /api/v1/stores/{storeId}/orders` + `/summary` cho owner hoặc staff có `ORDER_PROCESS`.
  - `AdminOrderController`: `GET /api/v1/admin/orders` (lọc `status`, `keyword`, `from`, `to`), `GET /{orderId}`; `OrderController` có `start-shipping`, `mark-delivered`, `cod-collected`.
  - `OrderCompletionScheduler` (60s): tự hoàn tất đơn `DELIVERED` sau **72 giờ** kể từ khi giao & thanh toán.
- **Payment (`PaymentController`, `PaymentTransactionController`):**
  - SePay webhook hỗ trợ HMAC (`X-SePay-Signature` + `X-SePay-Timestamp`) và API Key (`Authorization: Apikey ...`), đối chiếu tài khoản nhận, mã `MM[A-Z0-9]{8}` và số tiền; chống trùng theo `(provider, external_id)`.
- **OrderFunds, Wallet, Withdrawal & Dispute (`OrderFundsService`, `OrderFundsScheduler`, `DisputeController`, `WalletController`, `WithdrawalController`, `EscrowController`):**
  - Thanh toán thành công hoặc thu COD tạo `OrderFunds` (`HELD`). Quá `returnDeadline` (completed + 7 ngày), `OrderFundsScheduler` tự `CAPTURED` và ghi có vào `Wallet.availableBalance` của seller.
  - `DisputeController` (`/api/v1/disputes`): buyer mở tranh chấp khi đơn `COMPLETED` còn hạn đổi trả, có thể tự hủy & mở lại; Admin `PATCH /admin/{id}/review` (`APPROVE` tự hoàn tiền qua `OrderFundsService.refundDisputedOrder` vào ví buyer và đổi đơn sang `REFUNDED`, hoặc `REJECT`).
  - `WalletController`, `WithdrawalController` (có user self-cancel `POST /{id}/cancel` và `@Version` + unique `(wallet_id, idempotency_key)`), và `EscrowController` đều được bảo vệ `@PreAuthorize` chặt chẽ.

### 1.5 Appraisal, Offer, Chat, Notification, Storage & Analytics
- **Appraiser & Appraisal 6 bước:** Admin duyệt hồ sơ (`AdminAppraiserController`) tự động gán role `APPRAISER`; `AppraisalRequest` (shop có cooldown 24h sau 3 lần từ chối), `AppraiserApplication`, `AppraisalInvitation`, `AppraisalAssignment` (gồm `DIRECT_CLAIM` 0đ cho tin shop `PENDING_APPRAISAL` + tạo phòng chat thật qua `AppraisalConversationService`), `AppraisalReport` (chấp nhận sẽ đưa sản phẩm lên `ACTIVE` & gán `verifiedAppraiserId`), `AppraisalReview`, `AppraiserCommission`.
- **Offer & Chat:** 10 endpoint `/api/v1/offers/**`, 75%–<100% giá niêm yết, tối đa 3 lượt, TTL 24h, không cộng dồn voucher (`OFF_010`), `OfferChatEventListener` ghi thẻ vào `conversation`/`message` và phát live STOMP `/chat` (`/user/queue/messages`, `/user/queue/chat-reads`).
- **Notification & Outbox:** In-app notification lưu PostgreSQL (`NotificationEntity`), cursor pagination (`GET /api/v1/notifications`); Outbox (`notification_outbox`) → `OutboxPublisher` → SQS → `notification-lambda` → Brevo Email.
- **File Storage (`FileController`):** Presigned S3 upload/download 5p, kiểm tra nội dung thực tế PDFBox / ImageIO (`jpeg`/`png`/`webp` <= 16MP), `S3FileCleanupJob` dọn file mồ côi.
- **Voucher & Review & Analytics:** Platform/Shop vouchers + `/api/vouchers/available` + `voucher_redemptions` 1 lần/user; `StoreReviewController` (tạo + reply); `AdminAnalyticsController`, `SellerAnalyticsController`, `BuyerAnalyticsController`.

---

## PHẦN 2. QUY CHUẨN THIẾT KẾ THƯ MỤC & PHÂN TẦNG

Mô hình **Package by Feature (Modular Monolith)** gồm **31 packages cấp 1** dưới `com.moldy.moldymarket`:

```text
com.moldy.moldymarket/
├── adminaudit/                 # Nhật ký kiểm toán hành động Admin (/api/v1/admin/audit)
├── analytics/                  # Admin (overview), Seller (overview/revenue/top-products), Buyer (price-history)
├── appraisal/ | appraiser/ | commission/ # Hồ sơ Appraiser, quy trình 6 bước & hoa hồng
├── cart/ | order/ | payment/   # Giỏ hàng single-unit, CheckoutGroup, OrderFunds, SePay webhook
├── category/ | catalog/ | product/ | pricing/ | wishlist/ | review/
├── chat/ | notification/ | offer/
├── common/                     # ApiResponse, PagedResponse, ErrorCode, GlobalExceptionHandler, ratelimit, storage
├── config/                     # SecurityConfig, PaginationConfig, RoleInitializer, PermissionInitializer, CurrentUser
├── dispute/ | refund/          # Xử lý tranh chấp (+ hoàn tiền OrderFunds) & stub Refund
├── store/                      # Gian hàng, StoreStaff, StoreAccessGuard, SellerAvailabilityGuard
├── user/ | role/ | userrole/ | permission/ | security/
├── voucher/ | wallet/
└── controller/ | infrastructure/
```

### Quy tắc phân tầng & DTO / Entity
1. **Controller:** Validate `@Valid`, phân quyền `@PreAuthorize`, ủy quyền xử lý xuống Service.
2. **Service:** Chứa logic nghiệp vụ và quản lý transaction (`@Transactional(readOnly = true)` mặc định, `@Transactional` cho ghi), ném `AppException(ErrorCode.*)`, sử dụng `PESSIMISTIC_WRITE` theo thứ tự UUID khi khóa nhiều thực thể tránh deadlock.
3. **Mapper:** Dùng MapStruct compile-time (`@Mapper(componentModel = "spring")`).
4. **Pagination:** `PaginationConfig` đặt **1-based request `?page=1`** toàn cục (mặc định `size=20`, tối đa `100`) và hàm `validateSort(...)` whitelist trường sort. `PagedResponse` trả `page` 1-based; một số endpoint dùng Spring `Page` trực tiếp (`Page.number` 0-based) hoặc cursor token (Notification).

---

## PHẦN 3. QUY CHUẨN PHẢN HỒI & MÃ LỖI (`ApiResponse` & `ErrorCode`)

```json
{
  "success": true,
  "code": "SUCCESS",
  "message": "Request completed successfully",
  "data": { ... },
  "timestamp": "2026-12-08T08:00:00Z"
}
```

- **Ngoại lệ không bọc `ApiResponse<T>`:** `FileController` (`/api/v1/files/**`), `AppraiserCommissionController` (`/api/v1/appraiser/commissions/**`), `PaymentTransactionController` (`/api/v1/payment_transactions/webhook/{provider}`), `TestController`, và các endpoint `204 Void`.
- **`ErrorCode` chuẩn hóa:** Khai báo tập trung tại `common/exception/ErrorCode.java` theo tiền tố từng domain (`AUTH_*`, `USER_*`, `STORE_*`, `CAT_*`/`CATEGORY_*`, `PROD_*`, `REPORT_*`, `CART_*`, `ORDER_*`, `PAYMENT_*`, `OFF_*`, `CHAT_*`, `NOTIFICATION_*`, `VOUCHER_*`, `WALLET_*`, `DISPUTE_*`, `REFUND_*`, `APPRAISER_*`, `APPRAISAL_*`, `WISHLIST_*`, `REVIEW_*`, `FILE_*`, `COMMON_*`).
- **`CustomAuthenticationEntryPoint` & `CustomAccessDeniedHandler`:** Inject Jackson 3 `ObjectMapper` qua constructor để serialize đúng `Instant timestamp` khi trả JSON `401` (`UNAUTHENTICATED`) / `403` (`FORBIDDEN`).
