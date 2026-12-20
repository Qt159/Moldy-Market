# Kiến trúc Dispute Module (Khiếu nại & Phân xử Tranh chấp)

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`DisputeController.java`, `DisputeService.java`, `DisputeRequest.java`, `OrderFundsService.java`)

---

## 1. Tổng quan & Vai trò nghiệp vụ

Module `dispute` quản lý luồng khiếu nại sau khi đơn hàng hoàn tất giao nhận và đang trong thời hạn đổi trả (`returnDeadline = completedAt + 7 ngày`). Module gắn chặt với **`Order`** (trạng thái `DISPUTED`/`COMPLETED`/`REFUNDED`), **`OrderFunds`** (đóng băng giải ngân & hoàn tiền ví tự động) và **`FileStorageService`** (`FilePurpose.DISPUTE_EVIDENCE`).

- Feature flag kiểm soát bật/tắt module: `features.disputes.enabled` (`true` mặc định trong `application.yaml`).
- Ràng buộc 1-1: Mỗi đơn hàng chỉ có tối đa một bản ghi `DisputeRequest` (`uq_dispute_order(order_id)`). Nếu Buyer tự hủy (`CANCELLED`), có thể mở lại (`reopen`) trong thời hạn `returnDeadline`.

---

## 2. Trạng thái, Lý do & Chuyển đổi

### 2.1 `DisputeReason`
`ITEM_NOT_RECEIVED`, `NOT_AS_DESCRIBED`, `DAMAGED`, `WRONG_ITEM`, `OTHER`.

### 2.2 Vòng đời `DisputeStatus`

```mermaid
stateDiagram-v2
    [*] --> OPEN: Buyer tạo khiếu nại (Order: COMPLETED -> DISPUTED)
    OPEN --> CANCELLED: Buyer hủy (Order: DISPUTED -> COMPLETED)
    CANCELLED --> OPEN: Buyer mở lại trước returnDeadline (Order: COMPLETED -> DISPUTED)
    OPEN --> APPROVED: Admin quyết định APPROVE (OrderFunds -> REFUNDED, Wallet Buyer +tiền, Order -> REFUNDED)
    OPEN --> REJECTED: Admin quyết định REJECT (Order: DISPUTED -> COMPLETED, chờ OrderFundsScheduler giải ngân)
    PENDING_APPROVAL --> APPROVED: Admin APPROVE
    PENDING_APPROVAL --> REJECTED: Admin REJECT
```

*(Ghi chú: Enum có `PENDING_APPROVAL` được kiểm tra cùng `OPEN` trong `requireOpenDispute`, mặc định tạo mới đi từ `OPEN`.)*

---

## 3. Ràng buộc an toàn & Phân quyền

| Endpoint (`/api/v1/disputes`) | Quyền (`@PreAuthorize`) | Điều kiện & Logic Service |
| :--- | :--- | :--- |
| `POST /` | `DISPUTE_CREATE` | Khóa `Order` (`findByIdForUpdate`); chỉ chủ đơn (`order.buyerId == caller`) khi `OrderStatus.COMPLETED` và `now < order.returnDeadline`; hỗ trợ ảnh bằng `imageFileIds` (`FilePurpose.DISPUTE_EVIDENCE`) hoặc `imageUrls` (không truyền đồng thời cả hai); đổi `order.status = DISPUTED`. |
| `GET /{orderId}` | `DISPUTE_CREATE` hoặc `DISPUTE_RESPOND` | Chỉ Buyer hoặc Seller của đơn xem được; gắn `MediaViewResponse` từ S3 presigned download URL. |
| `GET /me` | `DISPUTE_CREATE` hoặc `DISPUTE_RESPOND` | Trả danh sách `DisputeSummaryResponse` của Buyer hiện tại. |
| `POST /{orderId}/cancel` | `DISPUTE_CREATE` | Chỉ Buyer hủy khi đang `OPEN`/`PENDING_APPROVAL`; trả `order.status = COMPLETED`. |
| `GET /admin`, `GET /admin/` | `DISPUTE_ADJUDICATE` + `hasRole('ADMIN')` | Danh sách toàn bộ khiếu nại cho Admin. |
| `GET /admin/{id}` | `DISPUTE_ADJUDICATE` + `hasRole('ADMIN')` | Chi tiết khiếu nại + bằng chứng S3 cho Admin. |
| `PATCH /admin/{id}/review` | `DISPUTE_ADJUDICATE` + `hasRole('ADMIN')` | Khóa `Order` trước khi xử lý; `APPROVE` gọi `orderFundsService.refundDisputedOrder(orderId)` (hoàn 100% `buyerPaidAmount` vào ví Buyer với idempotency `"dispute-refund:" + orderId`, đổi `OrderFunds -> REFUNDED`, `Order -> REFUNDED`); `REJECT` trả `Order -> COMPLETED`. Phát `DisputeStatusChangedEvent`. |

---

## 4. Tương tác với `OrderFundsScheduler`

- Khi đơn ở trạng thái `COMPLETED`, `OrderFundsScheduler` chỉ giải ngân cho Seller khi **`order.status == COMPLETED` và `order.returnDeadline <= cutoff`**.
- Nhờ `DisputeService` chuyển `Order` sang `DISPUTED` ngay khi tạo khiếu nại, `OrderFundsScheduler` **tự động bỏ qua không giải ngân** cho Seller trong suốt thời gian tranh chấp chờ Admin phân xử.
