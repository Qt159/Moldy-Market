# Search Engine — Technical Documentation

> **Dự án:** Moldy Market (`com.moldy.moldymarket`)  
> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Packages:** `com.moldy.moldymarket.product.search`, `ProductSearchService`, `ProductController`

---

## 1. Tổng quan & Công nghệ sử dụng

Search Engine của Moldy Market chạy trực tiếp trên **PostgreSQL (`pg_trgm` + GIN Index + `JSONB`)** thông qua **`NamedParameterJdbcTemplate`** (`ProductSearchRepository` + `ProductSearchSql`), **không** dùng Elasticsearch hay JPA Specification cho luồng `/search` và `/suggest`:

- **Endpoints (`ProductController`, `permitAll`):**
  - `GET /api/v1/products/search`: Tìm kiếm toàn văn không dấu / mờ, lọc đa tiêu chí, sắp xếp, phân trang 1-based và đếm Facets tùy chọn. Bảo vệ bởi `RateLimitPolicy.SEARCH_PER_IP` (**120 lượt / 1 phút / IP**).
  - `GET /api/v1/products/suggest?q=...`: Gợi ý tối đa `8` tiêu đề sản phẩm (`MIN_SUGGEST_LENGTH = 3`, `MAX_SUGGEST_LENGTH = 50`). Bảo vệ bởi `RateLimitPolicy.SUGGEST_PER_IP` (**60 lượt / 1 phút / IP**).

---

## 2. Chuẩn hóa văn bản & Khớp từ khóa

1. **Java Normalization (`SearchTextNormalizer`):** Chuyển lowercase (`Locale.ROOT`), thay `đ -> d`, tách và loại dấu Unicode (`\p{M}+`), thay ký tự ngoài `a-z0-9` thành khoảng trắng. Cột lưu sẵn trên `products`: `title_search` và `search_text`.
2. **Tokenization (`ProductSearchService.tokenize`):** Tách từ khóa `q`, loại trùng lặp, giới hạn tối đa **`MAX_TOKENS = 8`** từ (AND giữa các token).
3. **Truy vấn SQL (`ProductSearchSql.where`):**
   - Token ngắn (`< 4` ký tự): khớp chuỗi con `p.search_text LIKE :tl`.
   - Token từ `4` ký tự trở lên (`FUZZY_MIN_LENGTH = 4`): kết hợp `p.search_text LIKE :tl OR CAST(:tf AS text) <% p.search_text`.
   - `ProductSearchRepository` đặt `SET LOCAL pg_trgm.word_similarity_threshold = 0.3` trong `@Transactional(readOnly = true)` của `ProductSearchService`.

---

## 3. Điều kiện hiển thị công khai & Bộ lọc

### 3.1 Quy tắc hiển thị (`ProductSearchSql.VISIBILITY`)
Khớp 100% với `ProductSpecifications.sellerAndStoreVisible()`:
- `p.status = 'ACTIVE'` *(tin `PENDING_APPRAISAL`, `HIDDEN`, `SOLD`, `DELETED` không xuất hiện trên kết quả tìm kiếm)*
- Gian hàng (nếu `p.store_id IS NOT NULL`) không ở trạng thái `BLOCKED`
- Người bán cá nhân (nếu `p.store_id IS NULL`) đang ở trạng thái `ACTIVE`

### 3.2 Bộ lọc, Sắp xếp & Cửa sổ kết quả
- **Bộ lọc hỗ trợ (`ProductSearchRequest` -> `ProductSearchCriteria`):**
  - `categoryId` (List UUID — chọn danh mục gốc tự động bao gồm danh mục con qua `cat.id IN (:cats) OR cat.parent_id IN (:cats)`)
  - `condition` (List `ProductCondition`)
  - `minPrice`, `maxPrice` (`BigDecimal`, kiểm tra `minPrice <= maxPrice`)
  - `storeId` (`UUID`)
  - `sellerType` (`SellerType.STORE` hoặc `PERSONAL`)
  - `attr` (List chuỗi `key:value`, regex key `[A-Za-z0-9_]{1,30}`, value tối đa `50` ký tự; khác key nối `AND`, cùng key nối `OR`, tự dò kiểu `text`, `numeric`, `boolean` với `p.attributes @> jsonb_build_object(...)`)
- **Sắp xếp (`ProductSortOption`):** `relevance` (mặc định khi có `q`), `newest` (mặc định khi không có `q`), `price_asc`, `price_desc`. Công thức `relevance`: `2 * word_similarity(:qn, title_search) + word_similarity(:qn, search_text) + CASE WHEN title_search LIKE :qp THEN 1 ELSE 0 END`.
- **Giới hạn trang (`MAX_RESULT_WINDOW = 10_000`):** Từ chối nếu `offset + size > 10_000`; `countCapped` trả tối đa `10_000` (`capped = true` nếu vượt ngưỡng).
- **Response DTO (`ProductResponse`):** Mỗi item được làm giàu `imageFileIds`, presigned `media` views (`FileStorageService.getMediaViews`), `allowOffer`, `verifiedAppraiserId`, `catalogVariantKey`.

---

## 4. Facets (`?facets=true`)

Khi `facets = true`, `ProductSearchService.buildFacets` tính đồng thời 3 nhóm (mỗi nhóm bỏ qua bộ lọc của chính nó):
1. **Category Facets (`CategoryFacet`):** Gom số lượng từ sub-category lên root category kèm danh sách `children`, sắp xếp giảm dần theo `count`.
2. **Condition Facets (`ConditionFacet`):** Đếm theo từng `ProductCondition`.
3. **Price Range Facets (`PriceRangeFacet`):** Quét 1 lần bằng `COUNT(*) FILTER (WHERE ...)` theo các mốc `PRICE_BOUNDS = {500_000, 1_000_000, 3_000_000, 5_000_000, 10_000_000}` VNĐ.
