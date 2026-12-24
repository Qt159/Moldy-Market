# Category Management

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Package:** `com.moldy.moldymarket.category` (`CategoryController`, `CategoryService`, `Category`, `CategoryStatus`, `CategoryRepository`)

---

## 1. Tổng quan & Phân cấp 2 tầng

Moldy Market sử dụng cấu trúc danh mục đúng **2 cấp** (`Category.level` kiểm tra trong `CategoryService`):
- **Root Category (`parent_id = NULL`, `level = 1`):** Nhóm ngành hàng gốc (vd: Đồ điện tử, Đồ nội thất, Thời trang...).
- **Sub-category (`parent_id = root.id`, `level = 2`):** Danh mục con trực tiếp của Root. Không hỗ trợ cấp 3 (`CATEGORY_PARENT_NOT_ROOT` `CAT_006`).
- **Quy tắc gán sản phẩm (`validateProductCategory`):** Tin đăng (`Product`) bắt buộc phải gán vào **Sub-category đang `ACTIVE`** (`CATEGORY_NOT_LEAF` `CAT_005`) có danh mục cha cũng đang `ACTIVE` (`CATEGORY_INACTIVE` `CAT_004`).

---

## 2. Data Model (`categories`)

Entity `com.moldy.moldymarket.category.entity.Category`:
- `id` (`UUID`, PK)
- `name` (`String`, not null)
- `description` (`String`)
- `parent` (`@ManyToOne Category`, FK `parent_id`, nullable) & helper `getParentId()`
- `level` (`int`: `1` hoặc `2`)
- `status` (`CategoryStatus`: `ACTIVE`, `INACTIVE`)
- `createdAt`, `updatedAt` (`Instant`)

Unique constraint & Service validation: không cho phép trùng tên trong cùng cấp cha (`existsByParentIsNullAndName` cho root và `existsByParent_IdAndName` cho sub → `CATEGORY_NAME_ALREADY_EXISTS` `CAT_007`).

---

## 3. REST API Contract (`/api/v1/categories`)

| Method & Path | Auth / `@PreAuthorize` | Request / Response | Hành vi |
| :--- | :--- | :--- | :--- |
| `GET /api/v1/categories` | `permitAll` | `ApiResponse<List<CategoryResponse>>` | Trả cây danh mục 2 tầng gồm các Root `ACTIVE` kèm danh sách `children` `ACTIVE` (1 query `findAllByStatusOrderByLevelAscNameAsc`, build tree trong memory). |
| `GET /api/v1/categories/{id}` | `permitAll` | `ApiResponse<CategoryResponse>` | Chi tiết một danh mục `ACTIVE` kèm cờ `hasChildren`. |
| `POST /api/v1/categories` | `hasAuthority('CATEGORY_MANAGE')` | `CreateCategoryRequest { name, description?, parentId? }` | Tạo Root (`parentId=null`) hoặc Sub (`parentId` phải là Root). Trả `201 Created`. |
| `PUT /api/v1/categories/{id}` | `hasAuthority('CATEGORY_MANAGE')` | `UpdateCategoryRequest { name, description? }` | Cập nhật tên và mô tả, kiểm tra trùng tên cùng cha. |
| `DELETE /api/v1/categories/{id}` | `hasAuthority('CATEGORY_MANAGE')` | `204 No Content` | Chặn xóa nếu còn sub-category (`CAT_002`) hoặc đang có sản phẩm (`CAT_003`). |

---

## 4. Error Codes (`CategoryService`)

| Code | Enum | HTTP | Ý nghĩa |
| :--- | :--- | :---: | :--- |
| `CAT_001` | `CATEGORY_NOT_FOUND` | 404 | Không tìm thấy danh mục hoặc danh mục không còn `ACTIVE` khi gọi public GET. |
| `CAT_002` | `CATEGORY_HAS_CHILDREN` | 409 | Không thể xóa Root đang có danh mục con. |
| `CAT_003` | `CATEGORY_HAS_LISTINGS` | 409 | Không thể xóa danh mục đang có sản phẩm tham chiếu. |
| `CAT_004` | `CATEGORY_INACTIVE` | 400 | Danh mục (hoặc danh mục cha) đang ngưng hoạt động. |
| `CAT_005` | `CATEGORY_NOT_LEAF` | 400 | Sản phẩm chỉ được gắn vào Sub-category (level 2). |
| `CAT_006` | `CATEGORY_PARENT_NOT_ROOT` | 400 | Danh mục cha được chọn không phải Root (chặn tạo level 3). |
| `CAT_007` | `CATEGORY_NAME_ALREADY_EXISTS` | 409 | Tên danh mục bị trùng trong cùng một cấp cha. |
