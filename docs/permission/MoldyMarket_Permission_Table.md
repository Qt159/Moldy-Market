# MoldyMarket — Permission Table (RBAC)

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`PermissionConstants.java`, `PermissionInitializer.java`, `CustomUserDetailsService.java`, `StoreStaffService.java`, `StoreAccessGuard.java`)
> **Tổng số Role:** `5` (`USER`, `APPRAISER`, `STAFF`, `ADMIN`, `OWNER`) · **Tổng số Permission:** `37` mã quyền.

---

## 1. Roles & Cách cấp trong Code

| Role (`RoleConstants`) | Khi nào được gán | Lưu trữ trong DB |
| :--- | :--- | :--- |
| `USER` | Tự động khi đăng ký (`AuthenticationService.register`) | `user_roles (store_id = NULL)` |
| `APPRAISER` | Khi Admin duyệt hồ sơ (`AdminAppraiserController` / `AppraiserService`) hoặc backfill startup (`RoleInitializer`) | `user_roles (store_id = NULL)` |
| `OWNER` | Tự động khi user tạo gian hàng (`StoreService.registerStore`) | `user_roles (store_id = <storeId>)` |
| `STAFF` | Khi chủ shop thêm nhân viên (`StoreStaffService.addStaff`, xóa khi sa thải) | `user_roles (store_id = <storeId>)` + bảng `store_staff` & `store_staff_permissions` |
| `ADMIN` | Khởi tạo từ biến môi trường `ADMIN_EMAIL` lúc startup (`RoleInitializer`) | `user_roles (store_id = NULL)` |

> **Khác biệt quan trọng so với thiết kế ban đầu:** Hệ thống **không** sử dụng JWT `activeWorkspace` hay cờ boolean `is_appraiser`/`is_store_owner` trên bảng `users`. Mọi quyền được nạp trực tiếp từ `user_roles → role_permissions` (`FULL` + `CONDITIONAL`) và `store_staff_permissions` (chỉ nạp khi `store.status == ACTIVE`) trên từng request.

---

## 2. Danh sách 37 `PermissionConstants` theo Nhóm & Role Seed (`PermissionInitializer`)

Ký hiệu trong `PermissionInitializer`: `FULL` = mặc định có quyền theo Role · `CONDITIONAL` = nạp Authority từ Role nhưng kiểm tra điều kiện nghiệp vụ tại Service · `DELEGATED` = quyền chủ shop có thể cấp trong `StoreStaffService.ALLOWED_STAFF_PERMISSION`.

| Nhóm | Permission Code | `USER` | `APPRAISER` | `OWNER` | `STAFF` | `ADMIN` | Enforcement thực tế |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| **M2** | `PROFILE_MANAGE` | `FULL` | `FULL` | `FULL` | — | `FULL` | `UserController`, `WishlistController` |
| **M2** | `BANK_ACCOUNT_MANAGE` | `FULL` | `FULL` | `FULL` | — | — | Khai báo seed (dự phòng profile ngân hàng) |
| **M2** | `WORKSPACE_SWITCH` | `CONDITIONAL` | `FULL` | `FULL` | — | — | Khai báo seed |
| **M3** | `PRODUCT_CREATE` | `CONDITIONAL` | — | `FULL` | `DELEGATED` | — | `ProductController.create` *(legacy `AutoPricingController` chờ gỡ)* |
| **M3** | `PRODUCT_MANAGE_OWN` | `FULL` | — | `FULL` | `DELEGATED` | — | `ProductController` (`update`/`status`/`delete`), `StoreController.getMyStoreProducts` |
| **M3** | `APPRAISAL_REQUEST_CREATE` | `FULL` | — | `FULL` | `DELEGATED` | — | `AppraisalRequestController`, `AppraisalInvitationController`, `AppraisalAssignmentController`, `AppraisalReportController` (accept/reject), `AppraisalReviewController` |
| **M3** | `VOUCHER_SELLER_MANAGE` | `FULL` | — | `FULL` | — | — | `VoucherController` (`/api/shop/vouchers/**`, service kiểm tra chủ shop active) |
| **M4** | `APPRAISER_APPLY` | `CONDITIONAL` | — | — | — | — | `AppraiserController` (`/register`, `/me*`) |
| **M4** | `APPRAISAL_QUEUE_VIEW` | — | `FULL` | — | — | — | `AppraiserController`, `AppraisalRequestController.getOpenRequests`, `Appraisal*Controller`, `AppraiserCommissionController` |
| **M4** | `APPRAISAL_TASK_ACCEPT` | — | `CONDITIONAL` | — | — | — | `AppraiserApplicationController`, `AppraisalInvitationController` (accept/reject), `AppraisalAssignmentController` (`claim`/`start`/`cancel`) |
| **M4** | `APPRAISAL_SUBMIT` | — | `CONDITIONAL` | — | — | — | `AppraisalReportController.submit` |
| **M5** | `OFFER_CREATE` | `CONDITIONAL` | — | — | — | — | `OfferController` (tạo, `/sent`, `/product/{id}/active`, `/cancel`, cùng `OFFER_HANDLE` cho `/counter`/`/accept`/`/reject`/`/{id}`/`/{id}/history`) |
| **M5** | `OFFER_HANDLE` | `FULL` | — | `FULL` | `DELEGATED` | — | `OfferController.getReceived` + `StoreAccessGuard` |
| **M5** | `OFFER_OVERRIDE_FLOOR` | — | — | `FULL` | — | — | Khai báo seed (chưa dùng tại controller) |
| **M6** | `ORDER_PAY` | `FULL` | — | — | — | — | `CartController`, `CheckoutGroupController`, `PaymentController` |
| **M6** | `ORDER_TRACK` | `FULL` | — | — | — | — | `OrderController` (`/me`, `/{orderId}`), `PaymentController`, `StoreReviewController` |
| **M6** | `ORDER_CONFIRM_RECEIVED` | `FULL` | — | — | — | — | `OrderController.confirmReceived` |
| **M6** | `ORDER_PROCESS` | `FULL` | — | `FULL` | `DELEGATED` | — | `OrderController.sellerConfirm`, `StoreOrderController` qua `StoreAccessGuard` |
| **M6** | `ORDER_CANCEL` | `FULL` | — | `FULL` | `DELEGATED` | — | `OrderController.buyerCancel` |
| **M6** | `ORDER_RETURN_REQUEST` | `FULL` | — | — | — | — | Khai báo seed |
| **M6** | `ORDER_RETURN_HANDLE` | `FULL` | — | `FULL` | — | — | Khai báo seed |
| **M6** | `DISPUTE_CREATE` | `FULL` | — | — | — | — | `DisputeController` (tạo, xem, hủy) |
| **M6** | `DISPUTE_RESPOND` | `FULL` | — | `FULL` | — | — | `DisputeController` (xem chi tiết & `/me`) |
| **M6** | `REVIEW_CREATE` | `FULL` | — | — | — | — | `StoreReviewController.createReview` |
| **M6** | `CHAT_SEND` | `FULL` | — | `FULL` | `DELEGATED` | — | `ConversationController` + STOMP `/chat` |
| **M7** | `WALLET_VIEW` | `FULL` | `FULL` | `FULL` | — | — | `WalletController`, `WithdrawalController.getMyWithdrawals`, `AppraiserCommissionController` |
| **M7** | `WALLET_WITHDRAW` | `FULL` | `FULL` | `FULL` | — | — | `WithdrawalController` (create, cancel) |
| **M7** | `STORE_STATS_VIEW` | — | — | `FULL` | — | — | `SellerAnalyticsController` |
| **M8** | `STORE_REGISTER` | `CONDITIONAL` | — | — | — | — | `StoreController.registerStore` |
| **M8** | `STORE_STAFF_MANAGE` | — | — | `FULL` | — | — | `StoreStaffController` (CRUD staff trừ `/me`), `StoreController.updateMyStore` |
| **M8** | `STORE_WORKSPACE_ACCESS` | — | — | — | `FULL` | — | `StoreStaffController.getMyStaffProfile`, `StoreReviewController.replyToReview` |
| **M9** | `ADMIN_PORTAL_ACCESS` | — | — | — | — | `FULL` | `AdminOrderController`, `OrderController` (admin shipping/deliver/cod), `WithdrawalController` (admin), `EscrowController`, `ReferencePriceController`, `AdminAuditController` |
| **M9** | `PRODUCT_MODERATE` | — | — | — | — | `FULL` | `ProductController` (`remove`/`restore`/`admin`), `ProductReportController` (admin queue & resolve) |
| **M9** | `CATEGORY_MANAGE` | — | — | — | — | `FULL` | `CategoryController` (`POST`, `PUT`, `DELETE`) |
| **M9** | `USER_STORE_MANAGE` | — | — | — | — | `FULL` | `AdminUserController`, `UserController` (admin endpoints), `StoreController` (`getAllStores`, `updateStoreStatus`, `getStoreDetail`) |
| **M9** | `APPRAISER_APPROVE` | — | — | — | — | `FULL` | `AdminAppraiserController` |
| **M9** | `VOUCHER_SYSTEM_MANAGE` | — | — | — | — | `FULL` | `VoucherController` (`/api/admin/vouchers/**`) |
| **M9** | `DISPUTE_ADJUDICATE` | — | — | — | — | `FULL` | `DisputeController` (`/admin`, `/admin/{id}`, `/admin/{id}/review`) |
| **M9** | `LEGIT_POINTS_MANAGE` | — | — | — | — | `FULL` | Khai báo seed (chưa mở API điều chỉnh điểm) |
| **M9** | `ANALYTICS_SYSTEM_VIEW` | — | — | — | — | `FULL` | `AdminAnalyticsController` |

---

## 3. Ủy quyền Store Staff (`StoreStaffService` + `StoreAccessGuard`)

- **Whitelist 7 quyền cho phép Owner cấp cho Staff (`StoreStaffService.ALLOWED_STAFF_PERMISSION`):**
  `PRODUCT_CREATE`, `PRODUCT_MANAGE_OWN`, `APPRAISAL_REQUEST_CREATE`, `ORDER_PROCESS`, `ORDER_CANCEL`, `OFFER_HANDLE`, `CHAT_SEND`. Mọi Staff có sẵn `STORE_WORKSPACE_ACCESS` từ role `STAFF`.
- **Giới hạn & Chặn xung đột:** Tối đa **10 nhân viên / gian hàng**; cấm thêm chính Owner, Owner của shop khác, tài khoản `ADMIN`, hoặc tài khoản `APPRAISER`.
- **Cách `StoreAccessGuard` bảo vệ tài nguyên gian hàng:** Kiểm tra `store.status != BLOCKED` → nếu `store.ownerId == userId` thì cho phép → ngược lại kiểm tra user là `StoreStaff` của đúng `storeId` và tập `staff.permissions` chứa `permissionCode` yêu cầu (tránh lỗi Staff mượn quyền `USER` gốc như `ORDER_PROCESS` hay `PRODUCT_MANAGE_OWN` để đụng vào sản phẩm/đơn của shop).

---

## 4. Public Endpoints (`SecurityConfig.permitAll()`)

- Auth: `/api/v1/auth/**`, `/chat/**` (xác thực JWT trong `StompAuthInterceptor`), `/api/v1/payment_transactions/webhook/**` (xác thực HMAC/Apikey trong `SePayWebhookVerifier`).
- Public `GET`: `/api/v1/files/*/view`, `/api/v1/categories`, `/api/v1/categories/{id}`, `/api/v1/catalog/variants`, `/api/v1/catalog/variants/{key}/price-references`, `/api/v1/products`, `/api/v1/products/search`, `/api/v1/products/suggest`, `/api/v1/products/{id}`, `/api/v1/stores/{id}`, `/api/v1/appraisers/{id}`, `/api/v1/reviews/stores/{id}`, `/api/vouchers/available`.
- Swagger (`/v3/api-docs/**`, `/swagger-ui/**`): chỉ `permitAll` khi `springdoc.swagger-ui.enabled=true` (tắt mặc định ở `prod`).
