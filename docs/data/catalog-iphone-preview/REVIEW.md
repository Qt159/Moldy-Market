# Catalog iPhone thử nghiệm

Form đăng bán dùng danh mục Điện thoại hiện có. Chọn Apple, model và dung lượng để gợi ý tên bài. Người bán có thể nhập thủ công, tự nhập giá, ảnh và tình trạng, rồi đăng trực tiếp hoặc yêu cầu thẩm định như trước. Khi sửa bài, có thể đổi phiên bản hoặc chọn Nhập thủ công để gỡ phiên bản đã lưu.

## Chạy trên PostgreSQL local

Chạy từ repo backend với container PostgreSQL của dự án. Migration chạy trước khi khởi động phiên bản backend có catalog.

```powershell
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
Get-Content deploy/sql/20261205-iphone-catalog.sql -Raw |
  docker exec -i moldy-market-postgres sh -c 'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
if ($LASTEXITCODE -ne 0) { throw 'Catalog migration failed' }

$catalogSql = node docs/data/catalog-iphone-preview/prepare-iphone-catalog.mjs --sql
if ($LASTEXITCODE -ne 0) { throw 'Catalog preparation failed' }
$catalogSql |
  docker exec -i moldy-market-postgres sh -c 'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
if ($LASTEXITCODE -ne 0) { throw 'Catalog import failed' }
```

Script mặc định đọc `docs/data/ecommerce-catalog.json`. Có thể truyền đường dẫn bản export khác. Chạy bỏ `--sql` để xem JSON đã lọc trước khi nhập. Script chỉ lấy bốn model của bản thử, kiểm tra dung lượng, tình trạng và danh mục, rồi khử trùng theo mã tin. Khi nhập lại cùng file, các bản ghi đã tồn tại được bỏ qua.

## API và hiển thị

- `GET /api/v1/catalog/variants?categoryId={uuid}` trả các phiên bản thuộc danh mục đang hoạt động.
- `POST /api/v1/products` và `PUT /api/v1/products/{id}` nhận `catalogVariantKey` tùy chọn. Khi sửa bài, chuỗi rỗng gỡ phiên bản. Backend kiểm tra phiên bản thuộc đúng danh mục. Đổi hoặc gỡ phiên bản sẽ xóa nhãn thẩm định cũ.
- `GET /api/v1/catalog/variants/{key}/price-references` trả giá chào máy cũ của Chợ Tốt khi phiên bản có ít nhất 5 tin khác nhau trong 30 ngày. Mỗi tin chỉ đóng góp lần ghi nhận gần nhất. Giá trung vị, số mẫu và tối đa 5 đường dẫn được trả riêng khỏi giá sản phẩm.

File hiện có đủ 6 phiên bản và 39 tin cho bản thử. Giá được tính từ snapshot ngày 05/12/2026. Cần nhập snapshot mới định kỳ nếu muốn giữ số liệu tham khảo trên trang. CellphoneS và Thế Giới Di Động chưa có bản ghi sản phẩm trong snapshot này.
