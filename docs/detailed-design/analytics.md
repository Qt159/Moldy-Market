# Analytics Module — Detailed Design

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Packages:** `com.moldy.moldymarket.analytics.{admin,seller,buyer}`  
> **Consumers:** `Moldy-Market-Admin-Frontend` (`/dashboard`), `Moldy-Market-User-Frontend` (`/store/revenue`, `/products/:productId`)

---

## 1. Tổng quan kiến trúc Analytics

Hệ thống thống kê được chia theo **3 đối tượng sử dụng** độc lập (`admin`, `seller`, `buyer`), truy vấn trực tiếp trên PostgreSQL (JPA/JPQL `@Transactional(readOnly = true)`), chuẩn hóa múi giờ hiển thị **`Asia/Ho_Chi_Minh`** (`ZoneId.of("Asia/Ho_Chi_Minh")`):

| Nhóm | Controller | Base URL | Quyền truy cập (`@PreAuthorize`) | Mục đích chính |
| :--- | :--- | :--- | :--- | :--- |
| **Admin** | `AdminAnalyticsController` | `/api/v1/admin/analytics` | `hasRole('ADMIN') and hasAuthority('ANALYTICS_SYSTEM_VIEW')` | GMV, doanh thu hoàn tất, phí nền tảng, snapshot ký quỹ/rút tiền, xu hướng ngày, breakdown trạng thái đơn & phương thức thanh toán, top danh mục/gian hàng. |
| **Seller** | `SellerAnalyticsController` | `/api/v1/analytics/seller` | `hasAuthority('STORE_STATS_VIEW')` | KPI tổng quan theo `sellerId`, biểu đồ doanh thu theo ngày, top sản phẩm bán chạy. |
| **Buyer** | `BuyerAnalyticsController` | `/api/v1/analytics/buyer` | Authenticated (theo default `SecurityConfig`) | Lịch sử thay đổi giá của một sản phẩm đang hiển thị công khai (`product_price_history`). |

---

## 2. Admin Analytics (`GET /api/v1/admin/analytics/overview`)

### 2.1 Tham số & Giới hạn (`AdminAnalyticsService`)
- `from`, `to` (`LocalDate`, ISO `YYYY-MM-DD`, optional):
  - Mặc định: `to = today (Asia/Ho_Chi_Minh)`, `from = to.minusDays(29)` (30 ngày gần nhất).
  - Kiểm tra: `from <= to` và khoảng ngày `(to - from + 1) <= 366` ngày (`INVALID_REQUEST`).

### 2.2 Quy tắc tính toán
- **GMV (`gmv`):** Tổng `order.totalAmount` của các đơn được tạo trong `[from, to]` thuộc tập trạng thái `GMV_ELIGIBLE_STATUSES`: `PENDING_CONFIRMED`, `CONFIRMED`, `SHIPPING`, `DELIVERED`, `COMPLETED`, `DISPUTED`, `REFUNDED`.
- **Completed Revenue (`completedRevenue`):** Tổng doanh thu ròng của đơn `COMPLETED` trong khoảng ngày (`effectiveTime = completedAt ?? createdAt`), tính theo `netRevenue = totalAmount - shippingFee`.
- **Platform Fee Revenue (`platformFeeRevenue`):** Tổng phí nền tảng từ `OrderFunds` ở trạng thái `CAPTURED` trong `[from, to]`.
- **Average Order Value (`averageOrderValue`):** `completedRevenue / completedOrders.size()` (làm tròn `HALF_UP`, `0` chữ số thập phân; trả `0` nếu không có đơn hoàn tất).
- **Finance Snapshot (`finance`):** Số liệu tức thời toàn hệ thống từ `OrderFunds` theo `EscrowStatus` (`HELD`, `DISPUTED`, `CAPTURED`, `REFUNDED/RELEASED`) và `WithdrawalRequest` theo `WithdrawalStatus` (`PENDING`, `COMPLETED`).

### 2.3 Response DTO (`AdminAnalyticsOverviewResponse`)
Gồm các trường bản ghi (`record`):
- `range`: `{ from, to }`
- `summary`: `{ gmv, completedRevenue, platformFeeRevenue, averageOrderValue, totalOrders, completedOrders, cancelledOrders, disputedOrRefundedOrders, activeUsers, newUsersInRange, activeStores, activeProducts }`
- `finance`: `{ escrowHeldAmount, escrowHeldCount, escrowDisputedAmount, escrowDisputedCount, escrowCapturedAmount, escrowReleasedAmount, pendingWithdrawalAmount, pendingWithdrawalCount, completedWithdrawalAmount }`
- `dailyTrend`: `List<{ date, gmv, completedRevenue, orderCount, completedOrderCount }>` (lấp đầy đủ mọi ngày từ `from` đến `to`)
- `orderStatusBreakdown`: `List<{ status, count, amount }>`
- `paymentMethodBreakdown`: `List<{ method, count, amount }>`
- `topCategories`: Top `5` `{ categoryId, categoryName, orderCount, revenue }` (đơn `COMPLETED` trong kỳ)
- `topStores`: Top `5` `{ storeId, storeName, orderCount, revenue }` (đơn `COMPLETED` trong kỳ)

---

## 3. Seller Analytics (`/api/v1/analytics/seller`)

`SellerAnalyticsController` trích xuất `user.getUserId()` từ `@AuthenticationPrincipal CustomUserDetails user` và truyền `sellerId` vào `SellerAnalyticsService`:

| Method & Path | Params | Response DTO | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET /api/v1/analytics/seller/overview` | — | `SellerOverviewResponse { totalRevenue, totalOrders, activeProducts, soldProducts }` | Thống kê doanh thu hoàn tất, số đơn hoàn tất, số tin đang bán và đã bán của `sellerId`. |
| `GET /api/v1/analytics/seller/revenue` | `?from=YYYY-MM-DD&to=YYYY-MM-DD` (mặc định 30 ngày gần nhất) | `List<RevenueChartResponse> [{ date, revenue, orderCount }]` | Dữ liệu biểu đồ doanh thu theo từng ngày (`Asia/Ho_Chi_Minh`). Ném `IllegalArgumentException` nếu `from > to`. |
| `GET /api/v1/analytics/seller/top-products` | `?limit=5` (`1..20`) | `List<TopProductResponse> [{ productId, productName, totalSold, totalRevenue }]` | Top sản phẩm bán chạy nhất (mặc định `5`, tối đa `20`). |

---

## 4. Buyer Analytics (`/api/v1/analytics/buyer`)

| Method & Path | Quyền | Response DTO | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET /api/v1/analytics/buyer/products/{productId}/price-history` | Authenticated | `ProductPriceHistoryResponse { productId, productName, currentPrice, history: [{ oldPrice, newPrice, changedAt }] }` | Trả lịch sử biến động giá theo thứ tự tăng dần `changedAt` từ bảng `product_price_history`. Chỉ trả kết quả nếu sản phẩm thỏa `statusActive().and(sellerAndStoreVisible())`, ngược lại trả `PRODUCT_NOT_FOUND`. |

---

## 5. Phạm vi chưa triển khai từ bản nháp ban đầu

Các hạng mục sau từng xuất hiện trong tài liệu ý tưởng v1 nhưng **không có trong mã nguồn `main` (`2026-12-08`)**:
- Điểm uy tín người bán (`Trust & Reputation Score`) và bảng tổng hợp đánh giá chuyên sâu trong module Analytics.
- Bảng tổng hợp pre-computed theo tuần/tháng hoặc cache Redis riêng cho Analytics.
- Endpoint xuất báo cáo CSV/PDF từ Backend (chức năng export CSV đơn hàng hiện được thực hiện phía client tại Admin Frontend `src/lib/csvExport.js`).
