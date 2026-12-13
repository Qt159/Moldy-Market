# Triển khai các bản sửa từ security audit

## Cơ sở dữ liệu

Sao lưu và chạy các migration chưa áp dụng trước khi đưa Backend mới lên. Production dùng Hibernate `validate`.

Nếu môi trường chưa có schema cho báo cáo sản phẩm, thẩm định theo yêu cầu shop và catalog iPhone, chạy các migration `20261204-*` và `20261205-*` trong `deploy/sql` trước các file dưới đây.

1. [Sổ tiền đơn hàng](../../deploy/sql/20261206-order-funds.sql)
2. [Khóa và idempotency rút tiền](../../deploy/sql/20261206-withdrawal-hardening.sql)
3. [Lượt dùng voucher theo người mua](../../deploy/sql/20261206-voucher-redemptions.sql)
4. [Độ dài mô tả sản phẩm](../../deploy/sql/20261206-product-description-size.sql)
5. [Thời hạn khóa tài khoản và trạng thái khóa shop](../../deploy/sql/20261207-timed-account-locks.sql)

Kiểm tra các checkout đang mở khi chuyển phiên bản. Dữ liệu voucher được backfill tối đa một lượt mỗi voucher và mỗi người mua, ưu tiên giao dịch đã thanh toán. Nếu từng có nhiều checkout dùng cùng voucher, đối soát chúng riêng.

## Backend và phiên đăng nhập

- Chạy Backend với profile `local` trên máy phát triển và `prod` trên môi trường triển khai. CORS lúc deploy cần liệt kê chính xác HTTPS origin của User và Admin. Cấu hình `TRUSTED_REVERSE_PROXY_REGEX` theo IP của proxy kết nối trực tiếp. Ingress phải quản lý header chuyển tiếp và giới hạn truy cập trực tiếp vào Backend.
- Build mỗi frontend với `VITE_API_BASE_URL` là HTTPS origin Backend. Triển khai Backend trước hai frontend để có cookie riêng của Admin. Các phiên Admin cũ cần đăng nhập lại một lần. Access token mới nằm trong bộ nhớ và frontend khôi phục phiên qua cookie HttpOnly.
- Cookie chuẩn dùng `SameSite=Lax`. Ưu tiên đặt API và frontend cùng site. Triển khai cross-site cần kiểm tra chính sách cookie của trình duyệt cùng cấu hình `SECURITY_COOKIE_SAME_SITE=None`.
- Nếu SePay dùng `Authorization: Apikey …`, cấu hình `SEPAY_WEBHOOK_API_KEY` riêng. HMAC sử dụng `SEPAY_WEBHOOK_SECRET_KEY`. Đối chiếu tài khoản nhận với `SEPAY_BANK_ACCOUNT` tại môi trường staging.
- Checkout chuyển khoản có tổng bằng 0 bị từ chối trước lúc tạo giao dịch thanh toán. Kiểm tra các voucher có thể giảm hết giá trị đơn trước khi mở bán.
- Xác nhận Redis hỗ trợ TLS. Quy trình rút tiền production sử dụng quy trình chi trả thủ công.

## CloudFront và S3

- Dùng [mẫu Response Headers Policy](../../deploy/cloudfront/frontend-security-headers.yaml) cho User và Admin. Gán policy ID vào cache behavior phục vụ SPA sau khi xác nhận origin HTTPS/WSS của API, chat và media. Kiểm tra các header trả về trên đường dẫn tải trực tiếp và đường dẫn SPA. [Tài liệu CloudFront](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/modifying-response-headers.html)
- Thử upload, xem ảnh và gửi ảnh trong chat trên staging. Xác nhận URL presigned ràng buộc độ dài thực tế với nhà cung cấp lưu trữ. Xác nhận job dọn file chạy và cấu hình S3 Lifecycle chỉ trên prefix hoặc tag đã xác nhận dành riêng cho file tạm.
- Mở hai tab mỗi app, tải lại, đăng xuất một tab và thử đăng nhập User và Admin song song. Sau đó kiểm tra luồng checkout SePay, hủy checkout có voucher, rút tiền và làm mới kết nối chat.

## Hạng mục theo dõi

- Các API trả danh sách giao dịch ví, thanh toán, rút tiền, khiếu nại và voucher vẫn có kiểu phản hồi dạng mảng. Phân trang các API này cần cập nhật đồng thời bộ lọc, số đếm và màn hình dùng dữ liệu trong User và Admin. Đánh giá gian hàng đã có phân trang và số liệu tổng hợp trên toàn bộ đánh giá.
- Giữ các thư mục tài liệu của hai frontend vì chúng chứa hướng dẫn tích hợp và bàn giao đang được sử dụng.
