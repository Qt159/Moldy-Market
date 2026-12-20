# Detailed Design — Order Lifecycle (`order` & `order_funds`)

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`CheckoutGroupService.java`, `CheckoutPaymentService.java`, `CheckoutExpirationService.java`, `OrderService.java`, `OrderCompletionScheduler.java`, `OrderFundsService.java`, `OrderFundsScheduler.java`)

---

## 1. Kiến trúc 3 tầng: `CheckoutGroup` → `Order` → `OrderFunds`

1. **`CheckoutGroup` (`checkout_groups`):** Đại diện 1 phiên đặt hàng của Buyer, có thể gồm nhiều sản phẩm từ nhiều người bán / gian hàng khác nhau. Giữ chung `voucher_id`, `discount_amount`, `total_amount` và 1 `Payment` duy nhất.
2. **`Order` (`orders` + `order_items` + `order_status_history`):** Tách theo `OrderGroupKey(sellerId, storeId)`. Mỗi `Order` vận hành độc lập từ bước xác nhận → giao vận → hoàn tất → khiếu nại / giải ngân.
3. **`OrderFunds` (`order_funds`):** Ghi nhận số tiền đã thu của từng `Order` (`HELD`) và kiểm soát điểm chốt `CAPTURED` (cộng ví Seller) hoặc `REFUNDED` (hoàn ví Buyer).

---

## 2. Bảng chuyển đổi trạng thái `OrderStatus`

| Trạng thái | Nguồn chuyển tới | Chuyển đi hợp lệ | Tác nhân / Điều kiện |
| :--- | :--- | :--- | :--- |
| `PENDING_PAYMENT` | Tạo checkout `ONLINE_BANKING` | `CONFIRMED`, `CANCELLED`, `EXPIRED` | SePay webhook (`confirmOnline`), Buyer cancel, `CheckoutExpirationScheduler` (15p) |
| `PENDING_CONFIRMED` | Tạo checkout `COD` | `CONFIRMED`, `CANCELLED` | Seller/Owner `POST /seller/{orderId}/confirm`, Buyer cancel, Admin hủy khi khóa vĩnh viễn chủ shop |
| `CONFIRMED` | Thanh toán SePay xong hoặc Seller xác nhận COD | `SHIPPING`, `CANCELLED` (chỉ COD chưa thanh toán) | Admin `PATCH /admin/{orderId}/start-shipping`, Buyer cancel COD trước ship |
| `SHIPPING` | Admin giao vận | `DELIVERED` | Admin `PATCH /admin/{orderId}/mark-delivered` |
| `DELIVERED` | Admin báo đã giao | `COMPLETED` | Buyer `POST /buyer/{orderId}/confirm-received` (kèm thanh toán xong), hoặc `OrderCompletionScheduler` tự động sau **72h** kể từ lúc vừa `DELIVERED` vừa `paidAt != null` |
| `COMPLETED` | Buyer xác nhận / Auto 72h | `DISPUTED` (hoặc giữ `COMPLETED` sau khi `OrderFunds` `CAPTURED`) | Khi vào `COMPLETED`, tự gán **`returnDeadline = completedAt + 7 ngày`**. Quá `returnDeadline`, `OrderFundsScheduler` chuyển `OrderFunds` sang `CAPTURED`. |
| `DISPUTED` | Buyer mở tranh chấp trước `returnDeadline` | `COMPLETED`, `REFUNDED` | Buyer hủy / Admin `REJECT` → `COMPLETED`; Admin `APPROVE` → `REFUNDED` |
| `CANCELLED`, `EXPIRED`, `REFUNDED` | Trạng thái kết thúc | *(Terminal)* | Giải phóng reservation sản phẩm, hủy liên kết `Offer` và nhả `Voucher` nếu hủy/hết hạn trước thanh toán |

---

## 3. Quy tắc khóa & Chống Race Condition

1. **Thứ tự khóa nhất quán (`Deadlock Prevention`):** `CheckoutGroupService`, `CheckoutPaymentService`, `CheckoutExpirationService` và `OrderService` luôn khóa `CheckoutGroup` → `Payment` → các `Product` sắp xếp tăng dần theo `UUID` bằng `PESSIMISTIC_WRITE`.
2. **Đồ cũ đơn chiếc (`quantity = 1`):** `CheckoutGroupService` từ chối nếu `quantity != 1` (`ORDER_007`) hoặc trùng `productId` (`ORDER_005`); sản phẩm chỉ khóa bởi 1 `reserved_checkout_id` hợp lệ (`now < reservation_expires_at` hoặc `COD` đang giữ).
3. **Giá Offer & Chặn Voucher:** Nếu tồn tại `Offer` `ACCEPTED` còn hạn (`acceptedExpiresAt > now`, `checkoutGroupId == null`), checkout tự áp `offer.getPrice()` và từ chối áp voucher với `400 OFF_010` (`OFFER_VOUCHER_NOT_ALLOWED`).
4. **Hỗ trợ hủy COD từng phần:** Khi Buyer hủy 1 `Order` trong nhóm `PAY_ON_DELIVERY`, chỉ sản phẩm của đơn đó được mở bán lại; tổng tiền của `CheckoutGroup` và `Payment` giảm tương ứng. Nếu tất cả đơn trong nhóm COD bị hủy → nhóm chuyển `CANCELLED`, payment chuyển `FAILED`.

---

## 4. Sổ trạng thái & Lịch sử (`OrderStatusHistory`)

Mỗi lần chuyển trạng thái đơn hàng chính (xác nhận COD, giao hàng, giao thành công, thu COD, hủy, xác nhận nhận hàng / auto-complete), hệ thống ghi dòng kiểm toán vào `order_status_history(order_id, from_status, to_status, actor_id, note, created_at)`.
