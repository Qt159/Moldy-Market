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
13. [Bảng và chỉ mục hàng đợi thông báo](../../deploy/sql/notification_outbox.sql)
14. [Ràng buộc sổ tiền và đối soát đơn COD cũ](../../deploy/sql/20261227-order-funds-reconciliation.sql)

Kiểm tra các checkout đang mở khi chuyển phiên bản. Script `20261206-voucher-redemptions.sql` backfill tối đa một lượt mỗi voucher và mỗi người mua, ưu tiên checkout đã `PAID` (`status = 1`). Nếu từng có nhiều checkout dùng cùng voucher trước khi vá, đối soát riêng.

### K12 · Sổ tiền của đơn cũ

1. Dừng các tiến trình ghi và tác vụ giải ngân. Tạo bản sao, kiểm tra khả năng phục hồi và thử migration trên bản sao trước. Dùng bộ script cùng phiên bản với backend. Bước 5 và 12 của phiên bản này chấp nhận trạng thái mới khi chạy lại. Nếu đã chạy đủ bước 1–13 thì chỉ cần chạy bước 14. Không khởi động lại backend cũ sau khi đã ghi trạng thái mới.
2. Chạy [truy vấn đối soát đơn đã thu tiền](../../deploy/audit/paid-orders-without-funds.sql) trước và sau bước 14. Dùng `psql -X -v ON_ERROR_STOP=1` khi chạy script. Bước 14 cần các bảng của bản settlement, gồm cả `transfer_evidence`. Nếu thiếu bảng, khóa quá 5 giây, dòng mồ côi hoặc số tiền bất hợp lệ, dừng để đối chiếu dữ liệu. Giao dịch của bước 14 sẽ hoàn tác khi lỗi. Không xóa dòng hoặc tự điều chỉnh số tiền để vượt qua kiểm tra.
3. Bước 14 chỉ thêm bản ghi còn thiếu cho checkout COD một đơn đã thu tiền có người mua, số tiền và thời điểm khớp, không có escrow cũ. Đơn hoàn tiền (mã 8) chỉ được ghi `REFUNDED` khi có quyết định duyệt và đúng một giao dịch hoàn ví phù hợp. Nếu giao dịch cũ thiếu giờ ghi nhận, dùng giờ duyệt khiếu nại. Không tạo thêm giao dịch ví.
4. Phân loại từng dòng còn trong báo cáo. `MISSING` nghĩa là chưa đủ điều kiện dựng lại sổ tiền. `RECONCILIATION_REQUIRED` nghĩa là đã xác minh thu tiền nhưng chưa đủ bằng chứng kết luận khoản chi. Cả hai đều nằm ngoài luồng giải ngân tự động. Không cộng khoản đang đối soát vào tiền giữ hoặc chờ chuyển khoản.
5. Với đơn hoàn tất (mã 4), đối chiếu chủ shop tại thời điểm bán, lịch sử ví, escrow cũ, khiếu nại, chứng từ và sao kê ngân hàng. Lưu kết quả theo mã đơn và người xác minh. Thiếu giao dịch ví chưa đủ để kết luận chưa chuyển tiền. Không chuyển trạng thái hàng loạt hoặc tự chi lại. Khi có bằng chứng mới phải xử lý riêng theo từng đơn, vì chạy lại bước 14 không ghi đè sổ đã có.
6. Đối chiếu số dư và giao dịch ví, số lượt voucher, số dòng chờ đối soát và `ddl-auto: validate` trước khi mở ghi. Khi cần phục hồi, dừng ghi và khôi phục bản sao đã kiểm tra cùng phiên bản ứng dụng tương ứng.

#### Khi xác minh một đơn COD của shop chưa được chi

Chỉ thực hiện trên đúng DB và đúng đơn đã đối chiếu. Dừng tiến trình ghi. Người phụ trách cần kiểm tra độc lập mã đơn, UUID đơn, UUID chủ shop, số tiền, xác nhận chưa chuyển và mã hồ sơ đối soát. Không dùng dữ liệu của môi trường thử để duyệt lệnh ở môi trường khác.

Trong cùng phiên `psql` từ thư mục gốc backend, nạp [hàm xác nhận tạm](../../deploy/operations/confirm-unpaid-cod.sql) và truyền các biến đã đối chiếu. Nạp tệp chỉ tạo hàm trong phiên hiện tại. Việc gọi hàm và commit cho phép tác vụ giải ngân xử lý đơn khi khởi động lại.

```sql
\set ON_ERROR_STOP on
\i deploy/operations/confirm-unpaid-cod.sql
BEGIN;
SET LOCAL lock_timeout = '5s';
SELECT pg_temp.confirm_unpaid_cod(
    :'order_id'::uuid, :'order_code', :'owner_id'::uuid,
    :'amount'::numeric, :'review_reference', :'confirmed_not_paid'::boolean
);
COMMIT;
```

Hàm chỉ nhận xác nhận chưa chi rõ ràng cho một đơn hoàn tất đã hết hạn trả hàng. Điều kiện gồm đúng chủ shop, thanh toán COD khớp và không có giao dịch chi, hoàn, chứng từ, escrow hoặc khiếu nại chưa giải quyết. Hàm lưu chủ shop, mã hồ sơ, thời điểm và tài khoản DB rồi chuyển sổ tiền sang `HELD`. Hãy dùng tài khoản DB định danh được người thao tác. Gọi lại sẽ bị từ chối.

Sau khi bật lại tác vụ giải ngân, kiểm tra đúng một giao dịch ví của chủ shop nếu chưa liên kết ngân hàng. Nếu đã liên kết, kiểm tra lệnh `PENDING_BANK_TRANSFER` và xử lý theo quy trình nộp minh chứng. Nếu chủ shop thay đổi, dừng để đối soát lại. Với đơn đã chuyển tiền hoặc chưa đủ chứng cứ, không gọi hàm này.

### Nâng cấp từ bản trước

- Kiểm tra riêng `voucher_redemptions` và `notification_outbox` sau bước 7 và 13. Hibernate `validate` không kiểm tra các bảng chỉ được truy cập bằng SQL trực tiếp.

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
