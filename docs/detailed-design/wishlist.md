# Wishlist Module — Detailed Design

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Package:** `com.moldy.moldymarket.wishlist` (`WishlistController`, `WishlistService`, `WishlistItem`, `WishlistRepository`, `WishlistMapper`)

---

## 1. Tổng quan & Thiết kế dữ liệu

Module Wishlist cho phép người dùng lưu và quản lý danh sách sản phẩm yêu thích:

- **Entity `WishlistItem` (`@Table(name = "wishlist_items")`):**
  - `id` (`UUID`, PK)
  - `userId` (`UUID`, `nullable = false`)
  - `productId` (`UUID`, `nullable = false`)
  - `createdAt` (`Instant`, `nullable = false`)
  - **Unique Constraint:** `(user_id, product_id)` bảo đảm không trùng sản phẩm ở mức cơ sở dữ liệu.
- **Loại bỏ coupling:** Không khai báo `@ManyToOne` trực tiếp tới `User`/`Product`; chỉ kiểm tra tồn tại qua `ProductRepository.existsById(productId)` khi thêm mới.

---

## 2. REST API Contract (`/api/v1/wishlists`)

| Method & Path | Quyền (`@PreAuthorize`) | Tham số | Response | Mô tả & Hành vi |
| :--- | :--- | :--- | :--- | :--- |
| `POST /api/v1/wishlists/{productId}` | `PROFILE_MANAGE` | `productId` (`UUID`) | `201 Created` · `ApiResponse<WishlistItemResponse>` | Kiểm tra `Product` tồn tại (`PRODUCT_NOT_FOUND`), kiểm tra chưa lưu (`PRODUCT_ALREADY_WISHLISTED`), lưu mới. |
| `DELETE /api/v1/wishlists/{productId}` | `PROFILE_MANAGE` | `productId` (`UUID`) | `200 OK` · `ApiResponse<Void>` | Xóa theo `(userId, productId)`; nếu không tìm thấy trả `WISHLIST_ITEM_NOT_FOUND`. |
| `GET /api/v1/wishlists` | `PROFILE_MANAGE` | `?page=0&size=20` (`page >= 0`, `1 <= size <= 50`) | `200 OK` · `ApiResponse<Page<WishlistItemResponse>>` | Trả danh sách sắp xếp `createdAt DESC, id DESC`. |
| `GET /api/v1/wishlists/check/{productId}` | `PROFILE_MANAGE` | `productId` (`UUID`) | `200 OK` · `ApiResponse<Boolean>` | Trả `true` nếu sản phẩm đã có trong wishlist của user. |
| `GET /api/v1/wishlists/count` | `PROFILE_MANAGE` | — | `200 OK` · `ApiResponse<Long>` | Tổng số sản phẩm yêu thích của user hiện tại. |
| `GET /api/v1/wishlists/products/{productId}/count` | Public (`permitAll` theo GET /wishlists? Hoặc mở trong `SecurityConfig`) | `productId` (`UUID`) | `200 OK` · `ApiResponse<Long>` | Đếm tổng số người dùng đã yêu thích `productId` *(lưu ý kiểm tra rule `SecurityConfig`: hiện `/api/v1/wishlists/**` không nằm trong `permitAll`, nên thực tế cần token nếu `anyRequest().authenticated()`)*. |

---

## 3. Các method nội bộ bổ sung trong `WishlistService`

Ngoài 6 method phục vụ controller, `WishlistService` cung cấp các hàm tiện ích `@Transactional`:
- `clearWishlist(UUID userId)`
- `removeProductFromAllWishlists(UUID productId)`
- `hasWishlistItems(UUID userId)`
- `getWishlistedProductIds(UUID userId)`
