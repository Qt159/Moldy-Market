# MoldyMarket — Kiến trúc & Cơ chế Phân quyền (RBAC Authorization)

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`PermissionInitializer.java`, `PermissionConstants.java`, `CustomUserDetailsService.java`, `StoreAccessGuard.java`, `SecurityConfig.java`)

---

## 1. Kiến trúc RBAC 3 lớp

Hệ thống kết hợp **Role**, **37 Permission Codes (`PermissionConstants`)** và **Service-layer Resource Guards** (`StoreAccessGuard`, `SellerAvailabilityGuard`, `ChatAccessPolicy`):

1. **Roles (`roles`, `user_roles`):** 5 vai trò gốc `USER`, `APPRAISER`, `STAFF`, `ADMIN`, `OWNER`. `user_roles.store_id` lưu ngữ cảnh gian hàng cho `OWNER` và `STAFF`.
2. **Permissions (`permissions`, `role_permissions`):** 37 mã quyền chia làm 3 `GrantType`:
   - `FULL`: Có role là được nạp quyền.
   - `CONDITIONAL`: Nạp Authority từ Role, kiểm tra điều kiện nghiệp vụ tại Service (ví dụ: không tự mua/self-offer tin mình, số lượng bài tối đa, quyền sở hữu đối tượng).
   - `DELEGATED`: Quyền được Store Owner ủy quyền riêng cho từng nhân viên trong bảng `store_staff_permissions`.
3. **Resource & Store Guards:** Ngăn việc một user bình thường mang sẵn `ORDER_PROCESS`, `PRODUCT_MANAGE_OWN` hay `CHAT_SEND` từ role `USER` lại có thể thao tác lên tài nguyên của gian hàng nếu không phải Owner hoặc Staff được cấp quyền ở chính `storeId` đó.

---

## 2. Quy trình nạp quyền trên từng Request (`CustomUserDetailsService`)

`CustomUserDetailsService.buildUserDetails(User user)` nạp quyền trực tiếp từ DB (không đọc claim từ JWT):

1. Truy vấn `userRoleRepository.findAllByUserId(user.getId())` → sinh authority `ROLE_<name>` (ví dụ `ROLE_USER`, `ROLE_OWNER`, `ROLE_ADMIN`, `ROLE_APPRAISER`, `ROLE_STAFF`).
2. Truy vấn JPQL `rolePermissionRepository.findPermissionCodesByRoleIdsAndGrantTypeIn(roleIds, List.of(GrantType.FULL, GrantType.CONDITIONAL))` → nạp toàn bộ mã quyền `FULL` và `CONDITIONAL` thuộc các Role mà user nắm giữ.
3. Kiểm tra `storeStaffRepository.findByUserId(user.getId())`:
   - **Chỉ khi `staff.getStore().getStatus() == StoreStatus.ACTIVE`**, nạp tiếp tập `staff.getPermissions()` (thuộc whitelist 7 quyền của `StoreStaffService`) vào `authorities`.
   - Nếu gian hàng đang `BLOCKED`, nhân viên không được nạp bất kỳ quyền ủy quyền nào của shop.
4. Trả về `CustomUserDetails(user, authorities)` để Spring Security đánh giá các biểu thức `@PreAuthorize`.

---

## 3. Hai lớp bảo vệ Endpoint & Resource

### 3.1 Lớp Controller (`@PreAuthorize`)
Mọi endpoint cần bảo vệ dùng biểu thức với `PermissionConstants` (và `hasRole('ADMIN')` đối với nhóm Admin trọng yếu):

```java
// Nhóm Admin trọng yếu khóa kép Role + Permission:
@PreAuthorize("hasRole('ADMIN') and hasAuthority('" + PermissionConstants.ANALYTICS_SYSTEM_VIEW + "')")

// Nhóm thương mại dùng Permission Code:
@PreAuthorize("hasAuthority('" + PermissionConstants.OFFER_CREATE + "')")
```

Danh sách endpoint `permitAll()` công khai duy nhất nằm trong `SecurityConfig.securityFilterChain(...)` (gồm `/api/v1/auth/**`, `/chat/**`, `/api/v1/payment_transactions/webhook/**`, các GET public cho `categories`, `catalog/variants`, `products`, `stores/{id}`, `appraisers/{id}`, `reviews/stores/{id}`, `vouchers/available`, `files/*/view`, và Swagger khi bật ở local). Mọi endpoint khác yêu cầu `.authenticated()`.

### 3.2 Lớp Service (`StoreAccessGuard` & Ownership Checks)
`StoreAccessGuard` cung cấp 4 phương thức chuẩn dùng tại `ProductService`, `OfferService`, `OrderService`, `StoreOrderController`, `StoreService`:
- `requireStoreAccess(storeId, userId, permissionCode)`: Ném `STORE_001` nếu không tìm thấy shop, `STORE_004` (`STORE_BLOCKED`) nếu shop bị khóa, cho qua nếu `store.ownerId == userId`, hoặc kiểm tra nhân viên thuộc đúng `storeId` có `permissionCode` (ném `STORE_015` `STORE_ACCESS_DENIED`).
- `hasStorePermission(storeId, userId, permissionCode)`: Trả `boolean` (dùng cho lọc/phản hồi nhánh).
- `findAccessibleStoreId(userId, permissionCode)`: Tìm shop đang `ACTIVE` mà user làm Owner hoặc Staff có quyền tương ứng.
- `isStoreMember(storeId, userId)`: Kiểm tra user có phải Owner hoặc Staff của shop đó hay không (dùng chặn tự mua `ORDER_012`, chặn tự báo cáo tin `REPORT_003`, chặn thêm giỏ `CART_001`).

---

## 4. Seeders lúc khởi động (`RoleInitializer` & `PermissionInitializer`)

- **`RoleInitializer` (`@Order(1)`):** Tạo 5 role chuẩn (`USER`, `APPRAISER`, `STAFF`, `ADMIN`, `OWNER`), tạo tài khoản Admin mặc định từ `${ADMIN_EMAIL}`/`${ADMIN_PASSWORD}` với trạng thái `ACTIVE`, và thực hiện backfill role `APPRAISER` cho các hồ sơ đã `ACTIVE` trong `appraiser_profiles`.
- **`PermissionInitializer` (`@Order(2)`):** Seed đủ 37 mã quyền trong `ALL_PERMISSIONS` vào bảng `permissions` và ánh xạ `ROLE_FULL_PERMISSIONS` (`GrantType.FULL`) + `ROLE_CONDITIONAL_PERMISSIONS` (`GrantType.CONDITIONAL`) vào `role_permissions`.

---

## 5. Phản hồi lỗi bảo mật (`CustomAuthenticationEntryPoint`, `CustomAccessDeniedHandler`, `GlobalExceptionHandler`)

| Tình huống | HTTP Status | Code trong `ApiResponse` | Thành phần xử lý |
| :--- | :--- | :--- | :--- |
| Thiếu hoặc sai JWT trên route cần đăng nhập | `401 UNAUTHORIZED` | `UNAUTHENTICATED` | `CustomAuthenticationEntryPoint` (dùng Jackson 3 `ObjectMapper`) |
| Sai thông số/chữ ký tại `@PreAuthorize` | `403 FORBIDDEN` | `ACCESS_DENIED` (hoặc `COMMON_004` `FORBIDDEN`) | `CustomAccessDeniedHandler` / `GlobalExceptionHandler` |
| Tài khoản `LOCKED` hoặc `PENDING_VERIFICATION` | `403 FORBIDDEN` | `AUTH_003` / `AUTH_004` / `AUTH_008` | `AuthenticationService` / `JwtAuthenticationFilter` |
| Gian hàng bị khóa / Không đủ quyền shop | `403 FORBIDDEN` | `STORE_004` / `STORE_015` | `StoreAccessGuard` |
