# 14 - Backend Integration Matrix (Ma trận tích hợp Backend)

> **Cập nhật 2026-12-08 (v1.0 — Backend `main` `d262df2`):**
> Tài liệu đối chiếu **toàn bộ 45 controllers** (`44` `*Controller.java` + `AdminAuditController` trong `AdminAuditService.java`), `SecurityConfig.java`, `PermissionConstants.java` và trạng thái tích hợp thực tế với **User Frontend (`219d415`)** và **Admin Frontend (`b7b897f`)**.

---

## 0. Tổng quan & Trạng thái các Blockers lịch sử

| Hạng mục từng mở | Trạng thái trên `main` (`d262df2`) | Chi tiết xác minh trong mã nguồn |
| :--- | :---: | :--- |
| **B1/B2 — `@PreAuthorize` trên Wallet / Escrow / Withdrawal** | **ĐÃ ĐÓNG** | `WalletController` dùng `WALLET_VIEW` (+ ownership check cho `/balance`); `WithdrawalController` dùng `WALLET_VIEW` / `WALLET_WITHDRAW` / `ADMIN_PORTAL_ACCESS`; `EscrowController` dùng `ADMIN_PORTAL_ACCESS`. |
| **Appraisal `conversationId` giả** | **ĐÃ ĐÓNG** | `AppraisalConversationService` gọi thật `ConversationService.startOrGetConversation(sellerId, new StartConversationRequest(appraiserId))`. |
| **Admin Orders & Admin Analytics** | **ĐÃ ĐÓNG** | `AdminOrderController` (`/api/v1/admin/orders`, `/admin/orders/{orderId}`) và `AdminAnalyticsController` (`/api/v1/admin/analytics/overview`) đã triển khai và nối vào Admin Frontend. |
| **Account Timed Lock & Moderation Audit** | **ĐÃ ĐÓNG** | `AdminUserController` (`/lock`, `/unlock`, `/status-history`), `UserLockExpirationScheduler`, `ProductReportController` (`/api/v1/product-reports/**`, `/api/v1/admin/product-reports/**`), `AdminAuditController` (`/api/v1/admin/audit`). |
| **Chợ Tốt Catalog Variants & Voucher Redemptions** | **ĐÃ ĐÓNG** | `CatalogController` (`/api/v1/catalog/variants/**`), `VoucherController` (`/api/vouchers/available` + `/api/shop/vouchers/**` + `voucher_redemptions` + `reserved_quantity`). |
| **B13 — `GET /api/v1/orders/me` rỗng trả `404 ORDER_003`** | **VẪN MỞ (FE đã xử lý)** | `OrderService` ném `404 ORDER_003` khi user chưa có đơn; `Moldy-Market-User-Frontend` catch `404 ORDER_003` và quy đổi về `[]`. |
| **Follow Store & `Refund` entity** | **CHƯA TRIỂN KHAI** | Không có module Follow Store; `Refund.java` là stub rỗng (`DisputeService` hoàn tiền qua `OrderFundsService.refundDisputedOrder` → `WalletService.creditDisputeRefund`). |

---

## 1. Quy ước chung của Backend (Contract bắt buộc cho Frontend)

1. **Refresh Cookie tách biệt 2 portal:**
   - User FE gửi `X-Moldy-Auth: 1` (+ `withCredentials: true`) → Backend đặt/đọc cookie `moldy_refresh`.
   - Admin FE gửi `X-Moldy-Auth: admin` (+ `withCredentials: true`) → Backend đặt/đọc cookie `moldy_admin_refresh`.
   - `SameSite=Lax` (hoặc cấu hình theo môi trường); Access Token JWT trả về JSON (hết hạn 15 phút), lưu in-memory phía FE.
2. **Envelope & Ngoại lệ Raw JSON / `204 No Content`:**
   - Phần lớn API bọc trong `ApiResponse<T> { success, code, message, data, timestamp }`.
   - **`204 No Content`:** `DELETE /api/v1/categories/{id}`, `DELETE /api/v1/products/{id}`, `DELETE /api/v1/files/{fileId}`, `PATCH /api/v1/conversations/{id}/read`, `PATCH/DELETE /api/v1/notifications/**` (`read`, `unread`, `read-all`, `{id}`, `restore`), `DELETE /api/admin/reference-prices/{id}`, `DELETE /api/shop/vouchers/{code}`.
   - **RAW JSON (không bọc `ApiResponse`):** `FileController` (`/api/v1/files/**`), `AppraiserCommissionController` (`/api/v1/appraiser/commissions/**`), `PaymentTransactionController` (webhook SePay trả `{ "success": true }`), `TestController` (`/api/v1/test/protected`). WebSocket `/chat` cũng không bọc `ApiResponse`.
3. **Phân trang (`PaginationConfig` vs thủ công):**
   - `PaginationConfig` (`page` **1-based**): `PagedResponse { content, page, size, hasNext, totalElements }`, `ProductSearchResponse { items, page, size, totalElements, totalPages, totalCapped, facets }`, và các Spring `Page` của Admin/Appraisal (request `page=1`, response `Page.number` = `0`).
   - **0-based thủ công:** `ConversationController` (`GET /{id}/messages?page=0&size=4`), `WishlistController` (`GET /api/v1/wishlists?page=0&size=20`).
   - **Cursor-based:** `NotificationController` (`GET /api/v1/notifications?limit=20&token=...` → `NotificationPageResponse`).
   - **Không phân trang (`List`):** `orders/me`, `payments/my-payments`, `vouchers/available`, `admin/vouchers`, `shop/vouchers`, `categories`, `catalog/variants/**`, `analytics/seller/{revenue,top-products}`.
4. **URL Prefix không đồng nhất:** Phần lớn `/api/v1/...`; riêng `VoucherController` (`/api/vouchers`, `/api/admin/vouchers`, `/api/shop/vouchers`) và `ReferencePriceController` (`/api/admin/reference-prices`) dùng `/api/...` (không `v1`). *(Ghi chú: `AutoPricingController` `/api/pricing/auto` đã hủy bỏ tính năng, chờ dọn code).*
5. **Quyền nhân viên Shop:** Luôn lấy danh sách quyền thực tế của Staff tại `GET /api/v1/stores/my-store/staff/me`; không suy luận quyền trong gian hàng chỉ từ `permissions` tổng trên `GET /api/v1/users/me`.

---

## 2. Danh sách Endpoint `permitAll` (`SecurityConfig.java`)

Ngoài `/api/v1/auth/**`, `/error`, `/chat/**`, `/api/v1/payment_transactions/webhook/**`, và `GET /api/v1/files/*/view`, các endpoint `GET` công khai gồm:
- `GET /api/v1/categories`, `/api/v1/categories/{id:[0-9a-fA-F-]+}`
- `GET /api/v1/catalog/variants`, `/api/v1/catalog/variants/{key}/price-references`
- `GET /api/v1/products`, `/api/v1/products/search`, `/api/v1/products/suggest`, `/api/v1/products/{id:[0-9a-fA-F-]+}`
- `GET /api/v1/stores/{id:[0-9a-fA-F-]+}`
- `GET /api/v1/appraisers/{id:[0-9a-fA-F-]+}`
- `GET /api/v1/reviews/stores/{id:[0-9a-fA-F-]+}`
- `GET /api/vouchers/available`

*(Mọi endpoint khác đều yêu cầu JWT hợp lệ (`anyRequest().authenticated()`), ví dụ `GET /api/v1/appraisers/active`, `GET /api/vouchers/{code}`, `GET /api/v1/appraisal-reviews/appraisers/{appraiserId}`, `GET /api/v1/wishlists/products/{productId}/count` đều đi qua nhánh authenticated mặc định.)*

---

## 3. Ma trận 45 Controllers theo Phân hệ

### 3.1 Auth & Tài khoản (`AuthController`, `PasswordResetController`, `UserController`, `AdminUserController`)
| Controller | Base Path | Endpoints chính & Quyền | Consumer |
| :--- | :--- | :--- | :--- |
| `AuthController` | `/api/v1/auth` | `POST /register`, `/login`, `/refresh`, `/logout`, `/verify-email`, `/resend-verification` (`permitAll` + Bucket4j rate limit) | User FE, Admin FE |
| `PasswordResetController` | `/api/v1/auth` | `POST /forgot-password`, `POST /reset-password` (`permitAll` + OTP rate limit) | User FE |
| `UserController` | `/api/v1/users` | `GET /me` (auth), `PUT /me`, `PUT /me/password` (`PROFILE_MANAGE`); `GET /`, `GET /{id}`, `PUT /{id}/status` (`USER_STORE_MANAGE`) | User FE, Admin FE |
| `AdminUserController` | `/api/v1/admin/users` | `GET /`, `GET /{id}`, `PATCH /{id}/lock`, `PATCH /{id}/unlock`, `GET /{id}/status-history` (`USER_STORE_MANAGE`) | Admin FE |

### 3.2 Gian hàng, Nhân viên & Đánh giá (`StoreController`, `StoreStaffController`, `StoreReviewController`)
| Controller | Base Path | Endpoints chính & Quyền | Consumer |
| :--- | :--- | :--- | :--- |
| `StoreController` | `/api/v1/stores` | `POST /` (`STORE_REGISTER`); `GET /my-store`, `PUT /my-store`, `GET /my-store/products`; `GET /{storeId}/products` (auth); `GET /{id}` (`permitAll`); `GET /`, `PUT /{id}/status` (`USER_STORE_MANAGE`); `GET /admin/{storeId}` (`ADMIN` + `USER_STORE_MANAGE`) | User FE, Admin FE |
| `StoreStaffController` | `/api/v1/stores/my-store/staff` | `POST /`, `GET /`, `PUT /{staffId}/permissions`, `DELETE /{staffId}` (`STORE_STAFF_MANAGE`); `GET /me` (`STORE_WORKSPACE_ACCESS`) | User FE |
| `StoreReviewController` | `/api/v1/reviews` | `POST /` (`REVIEW_CREATE`); `GET /orders/{orderId}` (`ORDER_TRACK`); `GET /stores/{storeId}` (`permitAll`); `POST /{reviewId}/reply` (`STORE_WORKSPACE_ACCESS`) | User FE |

### 3.3 Danh mục, Sản phẩm, Báo cáo, Tìm kiếm, Catalog & Định giá
| Controller | Base Path | Endpoints chính & Quyền | Consumer |
| :--- | :--- | :--- | :--- |
| `CategoryController` | `/api/v1/categories` | `GET /`, `GET /{id}` (`permitAll`); `POST /`, `PUT /{id}`, `DELETE /{id}` (`CATEGORY_MANAGE`) | User FE, Admin FE |
| `ProductController` | `/api/v1/products` | `POST /` (`PRODUCT_CREATE`); `PUT /{id}`, `PATCH /{id}/status`, `DELETE /{id}` (`PRODUCT_MANAGE_OWN`); `GET /me` (auth); `GET /`, `/{id}`, `/search`, `/suggest` (`permitAll`); `GET /admin`, `PUT /{id}/remove`, `PUT /{id}/restore` (`PRODUCT_MODERATE`) | User FE, Admin FE |
| `ProductReportController` | `/api/v1` | `POST /product-reports/{productId}`, `GET /product-reports/me` (auth); `GET /admin/product-reports`, `PATCH /admin/product-reports/{id}` (`ADMIN` + `PRODUCT_MODERATE`) | User FE, Admin FE |
| `AutoPricingController` *(Deprecated)* | `/api/pricing/auto` | `POST` (`PRODUCT_CREATE`) — **đã hủy bỏ tính năng Auto Pricing, chờ gỡ code** | Legacy (chờ gỡ) |
| `ReferencePriceController` | `/api/admin/reference-prices` | `GET /`, `/{id}`, `POST /`, `PUT /{id}`, `DELETE /{id}` (`ADMIN_PORTAL_ACCESS`) | Admin FE |
| `CatalogController` | `/api/v1/catalog/variants` | `GET ?categoryId=`, `GET /{key}/price-references` (`permitAll`) | User FE |

### 3.4 Wishlist, Giỏ hàng, Voucher, Offer & Chat
| Controller | Base Path | Endpoints chính & Quyền | Consumer |
| :--- | :--- | :--- | :--- |
| `WishlistController` | `/api/v1/wishlists` | `POST /{productId}`, `DELETE /{productId}`, `GET /`, `GET /check/{productId}`, `GET /count` (`PROFILE_MANAGE`); `GET /products/{productId}/count` (auth) | User FE |
| `CartController` | `/api/v1/carts` | `GET /`, `/summary`, `/by-seller`, `POST /items`, `PATCH /items/{listingId}`, `DELETE /items/{listingId}`, `DELETE /`, `GET /items/{listingId}/exists`, `GET /items/count` (`ORDER_PAY`) | User FE |
| `VoucherController` | `/api/vouchers`, `/api/admin/vouchers`, `/api/shop/vouchers` | `GET /api/vouchers/available` (`permitAll`); `GET /api/vouchers/{code}` (auth); `/api/admin/vouchers/**` (`VOUCHER_SYSTEM_MANAGE`); `/api/shop/vouchers/**` (`VOUCHER_SELLER_MANAGE`) | User FE, Admin FE |
| `OfferController` | `/api/v1/offers` | `POST /`, `PATCH /{id}/cancel`, `GET /sent`, `/product/{productId}/active` (`OFFER_CREATE`); `GET /received` (`OFFER_HANDLE`); `POST /{id}/counter`, `PATCH /{id}/{accept,reject}`, `GET /{id}`, `/{id}/history` (`OFFER_CREATE` \| `OFFER_HANDLE`) | User FE |
| `ConversationController` | `/api/v1/conversations` | `POST /`, `GET /`, `GET /{conversationId}/messages`, `PATCH /{id}/read` (`CHAT_SEND`) | User FE |
| `ChatController` | `/api/v1/chat-messages` + STOMP | `@MessageMapping("/conversations/{conversationId}/send")` (`/app/conversations/{id}/send` → `/user/queue/messages`, `/user/queue/errors`) | User FE |

### 3.5 Đặt hàng, Thanh toán, Khiếu nại, Ví & Rút tiền
| Controller | Base Path | Endpoints chính & Quyền | Consumer |
| :--- | :--- | :--- | :--- |
| `CheckoutGroupController` | `/api/v1/checkout-groups` | `POST /` (`ORDER_PAY`); `GET /{id}` (`ORDER_PAY` \| `ORDER_TRACK`) | User FE |
| `OrderController` | `/api/v1/orders` | `GET /me` (`ORDER_TRACK`); `GET /{orderId}` (`ORDER_TRACK` \| `ORDER_PROCESS` \| `ADMIN_PORTAL_ACCESS`); `POST /buyer/{orderId}/cancel` (`ORDER_CANCEL`); `POST /buyer/{orderId}/confirm-received` (`ORDER_CONFIRM_RECEIVED`); `POST /seller/{orderId}/confirm` (`ORDER_PROCESS`); `PATCH /admin/{orderId}/start-shipping`, `/mark-delivered`, `POST /admin/{orderId}/cod-collected` (`ADMIN_PORTAL_ACCESS`) | User FE, Admin FE |
| `StoreOrderController` | `/api/v1/stores/{storeId}/orders` | `GET /`, `GET /summary` (`isAuthenticated()`, kiểm tra `StoreAccessGuard` trong service) | User FE |
| `AdminOrderController` | `/api/v1/admin/orders` | `GET /`, `GET /{orderId}` (`ADMIN` + `ADMIN_PORTAL_ACCESS`) | Admin FE |
| `PaymentController` | `/api/v1/payments` | `GET /my-payments`, `GET /{id}` (`ORDER_PAY` \| `ORDER_TRACK`) | User FE |
| `PaymentTransactionController` | `/api/v1/payment_transactions/webhook` | `POST /{provider}` (`permitAll`, verify chữ ký SePay HMAC/Apikey) | SePay Webhook |
| `DisputeController` | `/api/v1/disputes` | `POST /`, `POST /{orderId}/cancel` (`DISPUTE_CREATE`); `GET /{orderId}`, `/me` (`DISPUTE_CREATE` \| `DISPUTE_RESPOND`); `GET /admin`, `/admin/{id}`, `PATCH /admin/{id}/review` (`DISPUTE_ADJUDICATE`) | User FE, Admin FE |
| `WalletController` | `/api/v1/wallets` | `GET /me`, `/me/transactions` (`WALLET_VIEW`); `GET /{userId}/balance` (`WALLET_VIEW` + own userId hoặc `ADMIN_PORTAL_ACCESS`) | User FE |
| `EscrowController` | `/api/v1/escrows` | `POST /hold`, `/orders/{orderId}/capture`, `/orders/{orderId}/release` (`ADMIN_PORTAL_ACCESS`) | Internal / Admin |
| `WithdrawalController` | `/api/v1/withdrawals` | `GET /me` (`WALLET_VIEW`); `POST /`, `POST /{id}/cancel` (`WALLET_WITHDRAW`); `GET /admin`, `PATCH /{id}/{approve,complete,reject,fail}` (`ADMIN_PORTAL_ACCESS`) | User FE, Admin FE |

### 3.6 Thẩm định, Analytics, Thông báo, Tệp & Hệ thống
| Controller | Base Path | Endpoints chính & Quyền | Consumer |
| :--- | :--- | :--- | :--- |
| `AppraiserController` | `/api/v1/appraisers` | `POST /register` (`APPRAISER_APPLY`); `GET/PUT /me`, `/me/status`, `PATCH /me/{deactivate,reactivate}` (`APPRAISER_APPLY` \| `APPRAISAL_QUEUE_VIEW`); `GET /active` (auth); `GET /{appraiserId}` (`permitAll`) | User FE |
| `AdminAppraiserController` | `/api/v1/admin/appraisers` | `GET /`, `/pending`, `/{id}`, `/{id}/status`, `PATCH /{id}/{approve,reject,suspend,resume}` (`APPRAISER_APPROVE`) | Admin FE |
| `AppraisalRequestController` | `/api/v1/appraisal-requests` | `POST /`, `GET /my-requests`, `PATCH /{requestId}/cancel` (`APPRAISAL_REQUEST_CREATE`); `GET /market/open` (`APPRAISAL_QUEUE_VIEW`); `GET /{requestId}` (cả 2 quyền) | User FE |
| `AppraiserApplicationController` | `/api/v1` | `POST /appraisal-requests/{requestId}/applications`, `PATCH /appraisal-applications/{id}/withdraw` (`APPRAISAL_TASK_ACCEPT`); `GET /appraisal-requests/{id}/applications` (`APPRAISAL_REQUEST_CREATE`); `GET /appraisal-applications/my-applications` (`APPRAISAL_QUEUE_VIEW`); `GET /appraisal-applications/{id}` | User FE |
| `AppraisalInvitationController` | `/api/v1` | `POST/GET /appraisal-requests/{id}/invitations`, `PATCH .../cancel` (`APPRAISAL_REQUEST_CREATE`); `GET /my-invitations` (`APPRAISAL_QUEUE_VIEW`); `PATCH .../accept`, `.../reject` (`APPRAISAL_TASK_ACCEPT`); `GET /appraisal-invitations/{id}` | User FE |
| `AppraisalAssignmentController` | `/api/v1/appraisal-assignments` | `POST /claim/{requestId}`, `PATCH /{id}/start` (`APPRAISAL_TASK_ACCEPT`); `POST /select-appraiser`, `GET /seller/my-assignments` (`APPRAISAL_REQUEST_CREATE`); `GET /my-assignments` (`APPRAISAL_QUEUE_VIEW`); `GET /{id}`, `PATCH /{id}/cancel` | User FE |
| `AppraisalReportController` | `/api/v1/appraisal-reports` | `POST /assignments/{id}` (`APPRAISAL_SUBMIT`); `PATCH /{id}/{accept,reject}` (`APPRAISAL_REQUEST_CREATE`); `GET /{id}`, `GET /assignments/{id}/history` | User FE |
| `AppraisalReviewController` | `/api/v1/appraisal-reviews` | `POST /assignments/{id}`, `GET /my-reviews` (`APPRAISAL_REQUEST_CREATE`); `GET /assignments/{id}` (`APPRAISAL_REQUEST_CREATE` \| `APPRAISAL_QUEUE_VIEW`); `GET /appraisers/{appraiserId}` (auth) | User FE |
| `AppraiserCommissionController` | `/api/v1/appraiser/commissions` | `GET /my`, `GET /{commissionId}` (`APPRAISAL_QUEUE_VIEW` + `WALLET_VIEW`, trả RAW JSON) | User FE |
| `AdminAnalyticsController` | `/api/v1/admin/analytics` | `GET /overview` (`ADMIN` + `ANALYTICS_SYSTEM_VIEW`) | Admin FE |
| `SellerAnalyticsController` | `/api/v1/analytics/seller` | `GET /overview`, `/revenue`, `/top-products` (`STORE_STATS_VIEW`) | User FE |
| `BuyerAnalyticsController` | `/api/v1/analytics/buyer` | `GET /products/{productId}/price-history` (auth) | User FE |
| `NotificationController` | `/api/v1/notifications` | `GET /`, `/unread-count`, `/{id}`, `PATCH /read-all`, `/{id}/read`, `/{id}/unread`, `/{id}/restore`, `DELETE /{id}` (auth) | User FE |
| `FileController` | `/api/v1/files` | `GET /{fileId}/view` (`permitAll`, `302`); `POST /presigned-url`, `POST /{fileId}/confirm`, `GET /{fileId}/download-url`, `DELETE /{fileId}` (auth, trả RAW JSON) | User FE, Admin FE |
| `AdminAuditController` | `/api/v1/admin/audit` | `GET /?action=` (`ADMIN` + `ADMIN_PORTAL_ACCESS`) | Admin FE |
| `TestController` | `/api/v1/test` | `GET /protected` (auth, RAW JSON, endpoint test kết nối) | Smoke test |
