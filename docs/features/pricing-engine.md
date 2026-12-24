# Định giá qua Thẩm định viên (`Appraiser`) & Dữ liệu Giá tham chiếu

> **Cập nhật theo quyết định nghiệp vụ & mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Trạng thái Auto Pricing (`POST /api/pricing/auto`):** **ĐÃ HỦY BỎ HOÀN TOÀN** khỏi phạm vi chức năng; hệ thống chỉ lấy **Thẩm định viên chuyên môn (`Appraiser / Appraisal`)** làm cơ chế định giá chính, kết hợp dữ liệu tham chiếu từ **Market Catalog Chợ Tốt** và **Bảng Giá tham chiếu Admin**.

---

## 1. Trọng tâm định giá: Thẩm định viên chuyên môn (`Appraiser`)

Thay vì tính giá tự động theo công thức khấu hao máy móc, Moldy Market tập trung vào cơ chế **thẩm định thực tế bởi chuyên gia**:
- **Người bán tự đặt giá (`SELLER_SET`)** hoặc **gửi tin đi thẩm định (`PENDING_APPRAISAL` / `AppraisalRequest`)** để chuyên gia đánh giá tình trạng thực tế, đính kèm bằng chứng `APPRAISAL_EVIDENCE`, và đề xuất mức giá thẩm định (`assessedValue`).
- Khi người bán chấp nhận báo cáo thẩm định trên tin `PENDING_APPRAISAL`, sản phẩm được công bố lên sàn kèm giá đã thẩm định và huy hiệu chuyên gia (`verified_appraiser_id`).
- Tài liệu chi tiết đầy đủ quy trình 6 bước xem tại **[appraiser-appraisal-docs.md](../detailed-design/appraiser-appraisal-docs.md)**.

---

## 2. Dữ liệu Giá tham chiếu hỗ trợ (`Catalog` & `ReferencePrice`)

Hai nguồn dữ liệu tham chiếu sau vẫn được duy trì để hỗ trợ **người bán tham khảo khi đăng tin** và hỗ trợ **Thẩm định viên đối chiếu khi làm báo cáo** (`AppraisalRequestService.resolveReferencePrice`):

### 2.1 Market Catalog Biến thể & Giá tham chiếu Chợ Tốt (`CatalogController`)
Bổ sung từ `deploy/sql/20261205-iphone-catalog.sql` (`catalog_variants` + `catalog_price_observations`):

| Method & Path | Auth (`SecurityConfig`) | Params | Response |
| :--- | :--- | :--- | :--- |
| `GET /api/v1/catalog/variants` | `permitAll` | `?categoryId=<UUID>` (bắt buộc) | `ApiResponse<List<Variant { key, brand, model, storage }>>` (thuộc Category `ACTIVE`, sắp xếp theo brand, model, dung lượng). |
| `GET /api/v1/catalog/variants/{key}/price-references` | `permitAll` | `key` (mã biến thể) | `ApiResponse<List<PriceReference { source, kind, condition, sampleCount, medianPriceVnd, observedAt, samples[{ priceVnd, observedAt, url }] }>>`. Yêu cầu tối thiểu `MINIMUM_ASK_SAMPLES = 5` mẫu Chợ Tốt trong 30 ngày gần nhất (`MARKETPLACE_ASK`, `USED`). |

- Khi sản phẩm gắn `catalogVariantKey`, `AppraisalRequestService.resolveReferencePrice` ưu tiên lấy **`medianPriceVnd`** của biến thể này làm `referencePrice` trong `AppraisalRequestResponse`.

### 2.2 Bảng Giá tham chiếu Admin (`ReferencePriceController`)
Khi sản phẩm không có `catalogVariantKey` hoặc không đủ mẫu từ catalog Chợ Tốt, `AppraisalRequestService.resolveReferencePrice` khớp dự phòng theo tên sản phẩm / thuộc tính (`brand`, `model`) từ bảng **`reference_prices`**:

| Method & Path | Auth / `@PreAuthorize` | Request / Params | Response |
| :--- | :--- | :--- | :--- |
| `GET /api/admin/reference-prices` | `ADMIN_PORTAL_ACCESS` | `?keyword=&categoryId=&page=&size=` | `ApiResponse<Page<ReferencePriceResponse>>` |
| `GET /api/admin/reference-prices/{id}` | `ADMIN_PORTAL_ACCESS` | `id` (`UUID`) | `ApiResponse<ReferencePriceResponse>` |
| `POST /api/admin/reference-prices` | `ADMIN_PORTAL_ACCESS` | `ReferencePriceRequest { categoryId, brand, modelName, referencePrice > 0 }` | `201 Created` · `ApiResponse<ReferencePriceResponse>` |
| `PUT /api/admin/reference-prices/{id}` | `ADMIN_PORTAL_ACCESS` | `ReferencePriceRequest` | `ApiResponse<ReferencePriceResponse>` |
| `DELETE /api/admin/reference-prices/{id}` | `ADMIN_PORTAL_ACCESS` | `id` (`UUID`) | `204 No Content` |

---

## 3. Hạng mục Đã hủy bỏ & Lịch dọn dẹp (`Auto Pricing` Deprecated)

- **Đã loại bỏ khỏi định hướng sản phẩm:** Endpoint `POST /api/pricing/auto` (`AutoPricingController`), `AutoPricingService`, `DepreciationFactorHelper`, `PricingCalculationHelper`, bảng lịch sử `pricing_requests`, enum `PricingStrategy.AUTO_PRICING` (`ProductService.create` hiện từ chối mọi chiến lược khác `SELLER_SET` với `PRICING_STRATEGY_NOT_SUPPORTED`), và UI `AutoPricingPanel` ở User Frontend.
- **Trạng thái hiện tại:** Mã nguồn cũ thuộc `pricing.auto.*` và `Moldy-Market-User-Frontend/src/features/pricing/` vẫn còn nằm lại tạm trên nhánh `main` (`d262df2` / `219d415`) và sẽ được gỡ bỏ hoàn toàn ở đợt dọn mã nguồn riêng theo kế hoạch của nhóm.
