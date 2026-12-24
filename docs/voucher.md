# Voucher Module — Detailed Design

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Package:** `com.moldy.moldymarket.voucher` (`VoucherController`, `VoucherService`, `Voucher`, `DiscountType`, `VoucherIssuer`, `VoucherRepository`)

---

## 1. Tổng quan & Hai loại phát hành (`VoucherIssuer`)

Hệ thống hỗ trợ 2 cấp mã giảm giá với không gian quản lý tách biệt hoàn toàn:

| Loại (`VoucherIssuer`) | Chủ sở hữu / `store_id` | Quyền quản lý | Phạm vi áp dụng khi Checkout |
| :--- | :--- | :--- | :--- |
| **`PLATFORM`** | Toàn sàn (`store = NULL`) | Admin (`VOUCHER_SYSTEM_MANAGE`) qua `/api/admin/vouchers` | Áp dụng cho đơn hàng từ bất kỳ người bán/gian hàng nào (phân bổ tỷ lệ nếu checkout nhiều shop). |
| **`STORE`** | Gian hàng (`store = Store`) | Chủ shop (`VOUCHER_SELLER_MANAGE`) qua `/api/shop/vouchers` | Chỉ áp dụng khi tất cả item sử dụng voucher thuộc đúng `storeId` của voucher (`VOUCHER_STORE_MISMATCH` `VOUCHER_007`). |

### Cơ chế Chống Trùng Lượt Dùng & Giữ Chỗ (`voucher_redemptions` + `reserved_quantity`)
Bổ sung từ migration `deploy/sql/20261206-voucher-redemptions.sql`:
- **Giữ chỗ (`reserved_quantity`):** Khi tạo `CheckoutGroup` thanh toán `ONLINE_BANKING`, lượt dùng được giữ chỗ (`reserved_quantity += 1`); khi webhook SePay khớp thanh toán thì chốt (`finalizeReservation`), khi quá hạn 15 phút thì hoàn trả lượt giữ (`CheckoutExpirationService`). Với `COD`, tiêu dùng trực tiếp trừ `remaining_quantity`.
- **Chống dùng lặp theo tài khoản (`voucher_redemptions`):** Mỗi `(voucher_code, user_id)` chỉ được sử dụng / giữ chỗ 1 lần; vi phạm trả `409 Conflict` (`VOUCHER_ALREADY_USED` `VOUCHER_008`).
- **Cấm cộng dồn với Offer (`OFF_010`):** Trong `CheckoutGroupService.createCheckoutGroup`, nếu đơn đang áp dụng một `Offer` đã `ACCEPTED`, mọi `voucherCode` gửi kèm bị từ chối (`400 OFFER_VOUCHER_NOT_ALLOWED`).

---

## 2. Data Model (`vouchers` & `voucher_redemptions`)

- **Bảng `vouchers` (`Voucher.java`):** `code` (`PK`, max 50 ký tự, chuẩn hóa uppercase), `discountType` (`DiscountType`: `PERCENTAGE` / `FIXED`), `discountValue`, `remainingQuantity`, `reservedQuantity` (default `0`), `expiredAt`, `issuer` (`PLATFORM` / `STORE`), `store` (`@ManyToOne Store`, nullable), `minimumOrderValue`, `maximumDiscount`, `active` (`boolean`), `createdAt`, `updatedAt`.
- **Bảng `voucher_redemptions`:** `(id, voucher_code, user_id, checkout_group_id, status, created_at)` ngăn mỗi tài khoản dùng trùng một mã khuyến mãi.

---

## 3. REST API Contract (`/api/vouchers`, `/api/admin/vouchers`, `/api/shop/vouchers`)

*(Lưu ý prefix URL dùng `/api/...`, không có `/v1`)*:

| Nhóm | Method & Path | Auth / `@PreAuthorize` | Request / Params | Response (`ApiResponse<T>`) |
| :--- | :--- | :--- | :--- | :--- |
| **Public** | `GET /api/vouchers/available` | `permitAll` | `?storeIds=uuid1,uuid2` | `List<VoucherCheckResponse>` (liệt kê voucher `PLATFORM` và voucher `STORE` đang `active`, chưa hết hạn, còn lượt). |
| **Buyer** | `GET /api/vouchers/{code}` | Authenticated (`SecurityConfig` không liệt kê path này trong `permitAll`) | `code` (path) | `VoucherCheckResponse { code, discountType, discountValue, expiredAt, valid, issuer, storeId, minimumOrderValue, maximumDiscount }`. |
| **Admin** | `POST /api/admin/vouchers` | `VOUCHER_SYSTEM_MANAGE` | `CreateVoucherRequest` | `201 Created` · `VoucherResponse` (tạo voucher `PLATFORM`). |
| **Admin** | `GET /api/admin/vouchers` | `VOUCHER_SYSTEM_MANAGE` | — | `List<VoucherResponse>` (toàn bộ voucher hệ thống). |
| **Admin** | `GET /api/admin/vouchers/{code}` | `VOUCHER_SYSTEM_MANAGE` | `code` | `VoucherResponse`. |
| **Shop Owner** | `POST /api/shop/vouchers` | `VOUCHER_SELLER_MANAGE` | `CreateVoucherRequest` | `201 Created` · `VoucherResponse` (tạo voucher `STORE` thuộc shop của caller). |
| **Shop Owner** | `GET /api/shop/vouchers` | `VOUCHER_SELLER_MANAGE` | — | `List<VoucherResponse>` (voucher của shop mình). |
| **Shop Owner** | `GET /api/shop/vouchers/{code}` | `VOUCHER_SELLER_MANAGE` | `code` | `VoucherResponse`. |
| **Shop Owner** | `PUT /api/shop/vouchers/{code}` | `VOUCHER_SELLER_MANAGE` | `UpdateVoucherRequest { discountType, discountValue, remainingQuantity, expiredAt, minimumOrderValue?, maximumDiscount? }` | `VoucherResponse` (`issuer` & `store` giữ bất biến). |
| **Shop Owner** | `DELETE /api/shop/vouchers/{code}` | `VOUCHER_SELLER_MANAGE` | `code` | `204 No Content` (soft-deactivate `active = false`, không ảnh hưởng snapshot đơn cũ). |

---

## 4. Error Codes

| Code | Enum | HTTP | Ý nghĩa |
| :--- | :--- | :---: | :--- |
| `VOUCHER_001` | `VOUCHER_NOT_FOUND` | 404 | Không tìm thấy mã voucher. |
| `VOUCHER_002` | `VOUCHER_CODE_ALREADY_EXISTS` | 409 | Trùng mã code khi tạo mới. |
| `VOUCHER_003` | `VOUCHER_EXPIRED` | 422 | Voucher hết hạn hoặc `expiredAt` không hợp lệ / đã bị tắt. |
| `VOUCHER_004` | `VOUCHER_OUT_OF_STOCK` | 422 | Hết lượt sử dụng khả dụng (`remainingQuantity - reservedQuantity <= 0`). |
| `VOUCHER_005` | `VOUCHER_NOT_APPLICABLE` | 422 | Không áp dụng được cho giỏ hàng hiện tại. |
| `VOUCHER_006` | `VOUCHER_MINIMUM_ORDER_NOT_MET` | 422 | Chưa đạt `minimumOrderValue`. |
| `VOUCHER_007` | `VOUCHER_STORE_MISMATCH` | 422 | Voucher thuộc gian hàng khác. |
| `VOUCHER_008` | `VOUCHER_ALREADY_USED` | 409 | Tài khoản đã sử dụng hoặc đang giữ chỗ mã này (`voucher_redemptions`). |
| `OFF_010` | `OFFER_VOUCHER_NOT_ALLOWED` | 400 | Không thể dùng voucher chung với đơn đã áp dụng Offer `ACCEPTED`. |
