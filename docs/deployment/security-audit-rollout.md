# Triển khai các bản sửa từ security audit

> **Đối chiếu mã nguồn `main`:** `2026-12-08` (`d262df2`, `219d415`, `b7b897f`)

## Cơ sở dữ liệu

Sao lưu RDS và áp dụng đủ các script migration chưa chạy trước khi khởi động Backend bản mới. Profile `prod` bật Hibernate `ddl-auto: validate` nên app sẽ dừng khởi động nếu thiếu bảng/cột.

Thứ tự áp dụng các script cho bản settlement trong [`deploy/sql/`](../../deploy/sql/)

1. [Trạng thái chờ thẩm định trên sản phẩm](../../deploy/sql/20261204-product-pending-appraisal.sql)
2. [Báo cáo sản phẩm và nhật ký Admin Audit](../../deploy/sql/20261204-product-reports-admin-audit.sql)
3. [Duyệt thẩm định shop, cooldown và `verified_appraiser_id`](../../deploy/sql/20261204-shop-appraisal-approval.sql)
4. [Catalog biến thể iPhone và quan sát giá thị trường](../../deploy/sql/20261205-iphone-catalog.sql)
5. [Sổ tiền đơn hàng `order_funds`](../../deploy/sql/20261206-order-funds.sql)
6. [Độ dài mô tả sản phẩm (`varchar(2000)`)](../../deploy/sql/20261206-product-description-size.sql)
7. [Lượt dùng voucher theo người mua (`voucher_redemptions`)](../../deploy/sql/20261206-voucher-redemptions.sql)
8. [Khóa lạc quan `@Version` và idempotency rút tiền](../../deploy/sql/20261206-withdrawal-hardening.sql)
9. [Thời hạn khóa tài khoản (`locked_until`) và trạng thái khóa shop liên đới](../../deploy/sql/20261207-timed-account-locks.sql)
10. [Cập nhật ràng buộc trạng thái đối soát và thao tác Admin](../../deploy/sql/20261225-settlement-audit-actions.sql)
11. [Bổ sung người nhận xử lý và thời điểm nhận lệnh chuyển](../../deploy/sql/20261226-transfer-claims.sql)
12. [Quyết toán vào ví khi tài khoản ngân hàng không hợp lệ](../../deploy/sql/20261226-invalid-settlement-account.sql)

Kiểm tra các checkout đang mở khi chuyển phiên bản. Script `20261206-voucher-redemptions.sql` backfill tối đa một lượt mỗi voucher và mỗi người mua, ưu tiên checkout đã `PAID` (`status = 1`). Nếu từng có nhiều checkout dùng cùng voucher trước khi vá, đối soát riêng.

### Nâng cấp từ bản trước

- Chạy lại bước 5 nếu bảng `order_funds` còn dùng cấu trúc ba trạng thái. Kiểm tra bảng `checkout_vouchers` của tính năng voucher nhiều shop đã tồn tại rồi chạy lại bước 7 để thay ràng buộc duy nhất trên `checkout_id`. Bước 10 cập nhật hai ràng buộc CHECK mặc định do Hibernate tạo trên PostgreSQL.
- Dùng [truy vấn đối soát chỉ đọc](../../deploy/audit/settlement-recipients.sql) để tìm các đơn có người bán khác chủ shop, giao dịch ví thiếu hoặc lệch và khoản 0 đồng đang chờ chuyển. Xác minh chủ shop tại thời điểm chi tiền trước khi xử lý từng dòng. Truy vấn không thay đổi số dư.
- Hủy đơn cuối của shop sẽ hoàn lượt dùng voucher shop. Voucher sàn chỉ hoàn khi hủy hết nhóm. Các đơn còn lại giữ nguyên phần giảm đã phân bổ. QR chung chưa thanh toán vẫn hủy cả nhóm. Với đơn đã thanh toán, đối chiếu khoản hoàn theo từng đơn với giao dịch gốc.
- Đơn đã xác nhận được hoàn kho khi Admin hủy trước khi giao cho vận chuyển. Kiểm tra hàng đã gửi trước khi cho bán lại. Khoản giải ngân mới có giá trị 0 đồng chuyển từ `HELD` sang `CAPTURED` mà không phát sinh giao dịch.
- `GET /api/v1/withdrawals/admin/{id}` yêu cầu vai trò Admin và quyền `ADMIN_PORTAL_ACCESS`. Chỉ Admin đã nhận xử lý yêu cầu `PROCESSING` được xem số tài khoản đầy đủ và ghi nhật ký `WITHDRAWAL_ACCOUNT_VIEW`. Trạng thái `COMPLETED` trả minh chứng nếu có. Không lưu số tài khoản vào log hoặc bộ nhớ đệm của giao diện.
- Dùng `canOpenDispute` trên chi tiết đơn của người mua. Máy chủ kiểm tra lại quyền và thời hạn khi nhận yêu cầu.

### Trước khi bật phiên bản có hạn xác nhận và nhận lệnh chuyển

1. Đối soát các đơn `PENDING_CONFIRMED` cũ. Hạn xác nhận mặc định là 24 giờ (`order.confirmation.timeout-hours`, số nguyên dương), tính từ lúc đặt COD hoặc khi đơn online đã được thanh toán. Đơn cũ quá hạn có thể bị hủy ngay ở lần quét đầu tiên. Kiểm tra đồng hồ hệ thống, hàng đã giao ngoài hệ thống và khả năng hoàn ví trước khi chạy.
2. Kiểm tra `order.completion.enabled`. Khi tắt, cả tác vụ hủy đơn quá hạn và tự hoàn tất đều dừng, nhưng API vẫn chặn xác nhận muộn. Chu kỳ quét quá hạn mặc định là 60 giây (`order.confirmation.interval-ms`). Kiểm tra log `Failed to expire seller confirmation` và đối soát khoản giữ nếu thiếu hoặc lệch tiền.
3. Rà quyền nhân viên đang có `ORDER_PROCESS`. Chỉ bổ sung `ORDER_CANCEL` cho người được chủ shop cho phép hủy. Chủ shop vẫn quản lý đơn của shop mình.
4. Tạm dừng thao tác ngân hàng, kiểm tra sao kê của tất cả khoản `PENDING_BANK_TRANSFER` và lệnh rút `PROCESSING` còn mở. Bước 11 chỉ thêm cột, không xác định ai đã chuyển tiền trước đó. Dừng các phiên bản cũ còn cho hoàn tất không qua nhận việc, áp dụng SQL rồi triển khai đồng bộ backend và giao diện Admin.
5. Admin nhận khoản giải ngân bằng `POST /api/v1/admin/orders/{orderId}/settlement/claim` hoặc nhận lệnh rút đã duyệt bằng `POST /api/v1/withdrawals/admin/{id}/claim`. Kiểm tra mã đơn hoặc mã lệnh rút, tên, tài khoản, số tiền và sao kê trước khi chuyển. Dùng cùng tài khoản Admin để nộp minh chứng. Nếu nhận phản hồi 409, tải lại và dừng chuyển.
6. Nếu đã chuyển mà tải tệp lỗi, giữ nguyên lệnh và bổ sung minh chứng. Chỉ đánh dấu lệnh rút thất bại khi đã xác nhận tiền chưa rời ngân hàng. Nếu Admin phụ trách không thể tiếp tục, tạm dừng và đối soát thủ công. Không tự xóa thông tin nhận xử lý.

### K08 · Đối chiếu thông tin người thụ hưởng

Áp dụng bước 12 sau bước 11 trước khi khởi động backend với schema hiện có. Cập nhật cả hai giao diện cùng phiên bản. Kiểm tra các lệnh đang chờ với sao kê trước khi cho phép xử lý. Script không tự chuyển tiền hay cộng lại số dư.

1. Khi liên kết hoặc thay đổi ngân hàng, chủ shop kiểm tra tên người hưởng, tên ngân hàng, số tài khoản và xác nhận trách nhiệm. API cập nhật nhận `detailsConfirmed=true` cùng mật khẩu hiện tại. Gỡ liên kết không yêu cầu cờ này. Thay đổi chỉ áp dụng cho khoản chưa lập lệnh chuyển.
2. Admin đã nhận lệnh kiểm tra tài khoản tại ngân hàng. Khác ngân hàng chuyển và nhận vẫn được phép. Nếu tiền đã chuyển, chỉ nộp minh chứng. Nếu trạng thái ngân hàng chưa rõ hoặc còn giao dịch đang chờ, dừng và đối soát.
3. Chỉ khi xác định thông tin sai và chưa chuyển, chọn **Tài khoản không hợp lệ**. Nhập lý do gửi cho chủ shop, tránh ghi số tài khoản. Đối chiếu mã đơn và số tiền, xác nhận chưa chuyển rồi chọn **Cộng vào ví chủ shop**. Không dùng luồng này cho đơn cá nhân hay lệnh rút tiền.
4. Kiểm tra trạng thái `BANK_ACCOUNT_INVALID`, lý do, Admin đã nhận xử lý, thời gian quyết toán và đúng một giao dịch `ORDER_PAYOUT` vào ví chủ shop. Nếu mất kết nối, tải lại chi tiết và kiểm tra sổ ví trước khi tiếp tục. Không chuyển thêm qua ngân hàng.

## Backend và phiên đăng nhập

- Chạy Backend với profile `local` trên máy phát triển (`ddl-auto: update`, Mailpit, Bucket4j `memory`, optional Docker profile `local-s3` SeaweedFS `:8333`) và `prod` trên môi trường triển khai (`ddl-auto: validate`, Redis SSL, Swagger tắt).
- `CORS_ALLOWED_ORIGINS` liệt kê chính xác HTTPS origin của User và Admin. Cấu hình `TRUSTED_REVERSE_PROXY_REGEX` theo IP proxy/ALB kết nối trực tiếp để `server.forward-headers-strategy: native` tin cậy đúng header chuyển tiếp.
- Build mỗi frontend với `VITE_API_BASE_URL` là HTTPS origin Backend. Triển khai Backend trước hai frontend để hỗ trợ header `X-Moldy-Auth: admin` cấp cookie **`moldy_admin_refresh`** tách biệt khỏi **`moldy_refresh`**. Các phiên Admin cũ cần đăng nhập lại một lần. Access token nằm trong bộ nhớ/storage tách namespace và tự phục hồi qua cookie HttpOnly.
- Cookie mặc định dùng `SameSite=Lax` (`security.cookie.same-site`). Ưu tiên đặt API và frontend cùng site (eTLD+1); nếu triển khai cross-site cần đặt `SECURITY_COOKIE_SAME_SITE=None` (bắt buộc HTTPS).
- SePay webhook hỗ trợ cả `X-SePay-Signature` + `X-SePay-Timestamp` (`SEPAY_WEBHOOK_SECRET_KEY`) lẫn `Authorization: Apikey …` (`SEPAY_WEBHOOK_API_KEY`). Luôn đối chiếu `SEPAY_BANK_ACCOUNT` và kiểm tra thử tại staging.
- Checkout chuyển khoản online có tổng thanh toán bằng `0` bị từ chối trước lúc tạo bản ghi `Payment`. Kiểm tra các voucher giảm 100% trước khi phát hành.
- Xác nhận Redis hỗ trợ TLS trên `prod`. `wallet.withdrawal.auto-approval.enabled` mặc định là `false` (chi trả rút tiền thủ công qua Admin).

## CloudFront và S3

- Dùng [mẫu Response Headers Policy](../../deploy/cloudfront/frontend-security-headers.yaml) cho User và Admin sau khi điền đúng `ApiOrigin`, `ChatWebSocketOrigin` (`wss://...`) và `MediaOrigins` (S3/SeaweedFS). Kiểm tra các header CSP, HSTS, `X-Frame-Options: DENY` trên cả trang chủ, static assets và fallback SPA. [Tài liệu CloudFront](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/modifying-response-headers.html)
- Thử upload, xem ảnh (ImageIO/PDFBox magic-byte validation trong `FileContentValidator`) và chat trên staging. Bật `STORAGE_CLEANUP_ENABLED=true` để `S3FileCleanupJob` dọn file tạm/rejected định kỳ.
- Mở hai tab mỗi app, tải lại, đăng xuất một tab và thử đăng nhập User + Admin song song để xác nhận cô lập cookie hoàn chỉnh; kiểm tra tiếp luồng checkout SePay, hủy checkout có voucher, rút tiền + hủy rút tiền, timed lock và làm mới kết nối chat STOMP.

## Hạng mục theo dõi

- Các API trả danh sách giao dịch ví, thanh toán, rút tiền, khiếu nại và voucher hiện vẫn trả kiểu JSON mảng chưa phân trang (`PagedResponse`). Khi mở rộng phân trang về sau cần cập nhật đồng thời Frontend (User & Admin). Đánh giá gian hàng (`StoreReviewController`) đã có phân trang và điểm trung bình toàn cục.
- Giữ nguyên bộ tài liệu thiết kế/hướng dẫn tích hợp và bàn giao ở hai frontend để đồng bộ schema và hợp đồng API giữa 3 repository.
