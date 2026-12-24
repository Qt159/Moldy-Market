# Tính năng Giỏ hàng (Shopping Cart)

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Package:** `com.moldy.moldymarket.cart` (`CartController`, `CartService`, `Cart`, `CartItem`, `CartStatus`, `CartMapper`)

---

## 1. Kiến trúc & Quy tắc đặc thù cho đồ cũ đơn chiếc

Vì mỗi tin đăng trên Moldy Market là **1 sản phẩm đồ cũ đơn chiếc (`quantity = 1`)**, module Cart áp dụng các quy tắc chặt chẽ:
- **1 User ↔ 1 Giỏ hàng `ACTIVE`:** `CartService.getOrCreateActiveCart(userId)` khóa hàng `User` (`findByIdForUpdate`) để tránh tạo trùng giỏ khi request đồng thời.
- **Số lượng cố định `1` (`quantity = 1`):** `addToCart` thêm `CartItem(quantity = 1, priceAtAddTime = product.price)`. Nếu sản phẩm đã tồn tại trong giỏ thì giữ nguyên `1` dòng (chỉ cập nhật ghi chú `note` nếu gọi `PATCH /items/{listingId}`).
- **Kiểm tra khả dụng & Chặn tự mua (`CART_OWN_PRODUCT` `CART_001`):**
  - Sản phẩm phải ở trạng thái `ProductStatus.ACTIVE` và qua `SellerAvailabilityGuard.assertAvailable(product)` (người bán / gian hàng không bị khóa).
  - Cấm chủ sở hữu (`product.getSellerId().equals(userId)`) hoặc **bất kỳ thành viên gian hàng nào** (`storeAccessGuard.isStoreMember(product.getStoreId(), userId)`) thêm sản phẩm của shop mình vào giỏ (`403 CART_001`).
- **Tích hợp Checkout:** `CheckoutPaymentService` gọi `cartService.removePurchasedItems(buyerId, productIds)` khi thanh toán Online thành công hoặc khi hoàn tất thu tiền COD (`confirm-received` / `cod-collected`).

---

## 2. Data Model (`carts`, `cart_items`)

- **`Cart`:** `id`, `user` (`@ManyToOne User`), `status` (`CartStatus`: `ACTIVE`, `ABANDONED`, `COMPLETED`), `items` (`List<CartItem>`), `subtotal`, `totalItems`, `createdAt`, `lastUpdatedAt`, `abandonedAt`.
- **`CartItem`:** `id`, `cart`, `listingId` (`UUID`), `sellerId` (`UUID`), `quantity` (`1`), `priceAtAddTime`, `totalPrice`, `note`, `createdAt`, `updatedAt`. Unique `(cart_id, listing_id)`.

---

## 3. REST API Contract (`/api/v1/carts`)

Toàn bộ `CartController` yêu cầu `@PreAuthorize("hasAuthority('ORDER_PAY')")`:

| Method & Path | Request Body / Path Var | Response (`ApiResponse<T>`) | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET /api/v1/carts` | — | `CartResponse` | Lấy chi tiết giỏ hàng hiện tại. |
| `GET /api/v1/carts/summary` | — | `CartSummaryResponse` | Số lượng item và tổng tiền (badge navbar). |
| `GET /api/v1/carts/by-seller` | — | `List<CartItemsBySellerResponse>` | Nhóm sản phẩm theo từng người bán/gian hàng. |
| `POST /api/v1/carts/items` | `AddToCartRequest { listingId, note? }` | `201 Created` · `CartResponse` | Thêm sản phẩm (`quantity = 1`), chặn tự mua `CART_001`. |
| `PATCH /api/v1/carts/items/{listingId}` | `UpdateCartItemRequest { note? }` | `CartResponse` | Cập nhật ghi chú item trong giỏ (giữ `quantity = 1`). |
| `DELETE /api/v1/carts/items/{listingId}` | `listingId` (`UUID`) | `CartResponse` | Xóa 1 sản phẩm khỏi giỏ. |
| `DELETE /api/v1/carts` | — | `ApiResponse<Void>` | Xóa sạch toàn bộ sản phẩm trong giỏ. |
| `GET /api/v1/carts/items/{listingId}/exists` | `listingId` (`UUID`) | `Boolean` | Kiểm tra listing có đang nằm trong giỏ hay không. |
| `GET /api/v1/carts/items/count` | — | `Integer` | Đếm tổng số item trong giỏ. |
