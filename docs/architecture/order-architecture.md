# Kiến trúc Order Module — Moldy Market

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`CheckoutGroupController`, `OrderController`, `StoreOrderController`, `AdminOrderController`, `CheckoutGroupService`, `CheckoutPaymentService`, `CheckoutExpirationService`, `OrderService`, `OrderFundsService`, `OrderCompletionScheduler`, `OrderFundsScheduler`)

---

## 1. Tổng quan & Mô hình Dữ liệu

Module `order` điều phối toàn bộ quy trình đặt hàng, giữ chỗ sản phẩm đồ cũ đơn chiếc (`quantity = 1`), thanh toán nhóm nhiều gian hàng (`CheckoutGroup`), quản lý đơn hàng theo từng bên (Buyer / Store / Admin), tự động hoàn tất sau 72h và phối hợp sổ ký quỹ `order_funds`.

### Kiến trúc nhóm đơn (`CheckoutGroup` → N `Order`)
Một phiên đặt hàng có thể gồm nhiều sản phẩm từ nhiều người bán / gian hàng khác nhau. `CheckoutGroupService` nhóm theo `OrderGroupKey(sellerId, storeId)`:
- Sinh 1 `CheckoutGroup` & 1 `Payment` dùng chung.
- Sinh nhiều `Order` (`order_code` 10 ký tự độc nhất), mỗi `Order` xử lý vòng đời vận chuyển/xác nhận/hủy COD độc lập sau checkout.

---

## 2. Trách nhiệm các thành phần chính

| Thành phần | Chức năng thực tế trong mã nguồn |
| :--- | :--- |
| `CheckoutGroupController` (`/api/v1/checkout-groups`) | Tạo & xem chi tiết phiên checkout (`ORDER_PAY` / `ORDER_TRACK`). |
| `OrderController` (`/api/v1/orders`) | Buyer: `/me` *(trả `404 ORDER_003` khi rỗng)*, `/{orderId}`, `/buyer/{orderId}/cancel`, `/buyer/{orderId}/confirm-received`; Seller/Owner: `/seller/{orderId}/confirm` (COD); Admin (`ADMIN_PORTAL_ACCESS`): `/admin/{orderId}/{start-shipping,mark-delivered,cod-collected}`. |
| `StoreOrderController` (`/api/v1/stores/{storeId}/orders`) | Danh sách đơn có phân trang & thống kê tóm tắt (`/summary`) của gian hàng, phân quyền qua `StoreAccessGuard(ORDER_PROCESS)`. |
| `AdminOrderController` (`/api/v1/admin/orders`) | Danh sách toàn sàn (`status`, `keyword`, `from`, `to`) và chi tiết đơn cho Admin (`hasRole('ADMIN') and hasAuthority('ADMIN_PORTAL_ACCESS')`). |
| `CheckoutGroupService` | Khóa sản phẩm theo thứ tự UUID (`PESSIMISTIC_WRITE`), kiểm tra tự mua (`ORDER_012`), giữ chỗ 15p cho `ONLINE_BANKING`, áp giá `Offer` đã `ACCEPTED` + chặn voucher (`OFF_010`), hoặc áp voucher + ghi `voucher_redemptions`. |
| `CheckoutExpirationScheduler` / `Service` | Quét mỗi 60s để hết hạn các checkout online quá 15p chưa thanh toán, giải phóng reservation sản phẩm, unlink `Offer`, hoàn trả reservation/redemption `Voucher`. |
| `OrderCompletionScheduler` | Quét mỗi 60s để tự động chuyển `DELIVERED → COMPLETED` sau **72 giờ** kể từ khi giao hàng và đã thanh toán (`deliveredAt <= now-72h` và `paidAt <= now-72h`), đồng thời đặt `returnDeadline = +7 ngày`. |
| `OrderFundsService` & `OrderFundsScheduler` | Quản lý sổ tiền `order_funds` (`HELD → CAPTURED` giải ngân vào ví Seller sau 7 ngày `returnDeadline`, hoặc `REFUNDED` hoàn ví Buyer khi tranh chấp được Admin duyệt). |

---

## 3. Luồng chuyển trạng thái chính (`OrderStatus` — 10 giá trị)

1. **Online Banking:** `PENDING_PAYMENT` → *(SePay webhook `PaymentCompletedEvent`)* → `CONFIRMED` *(tạo `OrderFunds` `HELD`)* → *(Admin)* `SHIPPING` → *(Admin)* `DELIVERED` → *(Buyer confirm hoặc 72h)* `COMPLETED` → *(hết 7 ngày `returnDeadline`)* `OrderFunds` `CAPTURED`.
2. **COD:** `PENDING_CONFIRMED` → *(Seller Owner confirm)* `CONFIRMED` → *(Admin)* `SHIPPING` → *(Admin)* `DELIVERED` → *(Admin `cod-collected`, tạo `OrderFunds` `HELD`)* → *(Buyer confirm hoặc 72h)* `COMPLETED` → `OrderFunds` `CAPTURED`.
3. **Hủy / Hết hạn / Tranh chấp:**
   - Online chưa trả tiền: Buyer hủy một đơn → hủy cả `CheckoutGroup` → `CANCELLED` + giải phóng toàn bộ sản phẩm/voucher/offer.
   - COD chưa thanh toán (`PENDING_CONFIRMED` / `CONFIRMED`): Buyer hủy riêng từng đơn (`OrderStatus.CANCELLED`), cập nhật lại tổng tiền nhóm nếu nhóm còn đơn khác.
   - Tranh chấp: Khi `COMPLETED` và trước `returnDeadline`, Buyer mở dispute → `DISPUTED`. Admin `APPROVE` → hoàn ví + `REFUNDED`; `REJECT` → `COMPLETED`.

*(Các API và lỗi chi tiết đối chiếu tại [`../detailed-design/order-lifecycle.md`](../detailed-design/order-lifecycle.md) và [`../detailed-design/14-BACKEND-INTEGRATION-MATRIX.md`](../detailed-design/14-BACKEND-INTEGRATION-MATRIX.md)).*
