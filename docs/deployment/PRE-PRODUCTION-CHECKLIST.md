# Checklist trước khi đưa Moldy Market lên production

Dành cho bản demo đồ án tốt nghiệp gồm **User Frontend, Admin Frontend và Backend**.
Chạy lần đầu trên staging với dữ liệu mẫu, sau đó chạy lại mục 6 trên địa chỉ production trước khi chia sẻ.

**Ngày kiểm tra** ____ · **Người kiểm tra** ____

**Commit User** ____ (`219d415`+) · **Commit Admin** ____ (`b7b897f`+) · **Commit Backend** ____ (`d262df2`+)

**URL User** ____ · **URL Admin** ____ · **URL API** ____

Tick một mục khi đã thấy kết quả mong đợi. Với mục lỗi hoặc bị chặn, ghi mã mục, URL, bước thử và mã lỗi ở cuối file. Một mục ghi **Bắt buộc** còn lỗi hoặc chưa thử thì giữ bản demo trong phạm vi nội bộ.

## 1. An toàn cho bản demo công khai

- [ ] **Bắt buộc · 01** — Mở **Về chúng tôi** (`/about`) từ chân trang bằng cửa sổ ẩn danh, cả trên điện thoại. Nội dung nêu rõ đây là đồ án sinh viên, đơn hàng và giao nhận là mô phỏng, dữ liệu nhập để vận hành demo không được thu thập vì mục đích thương mại.
- [ ] **Bắt buộc · 02** — Thử toàn bộ các cách vào checkout (`/checkout`) và trang thanh toán. Bản công khai chỉ dùng tài khoản test / dữ liệu thử hoặc cấu hình SePay staging. Không để thông tin ngân hàng cá nhân thật trên môi trường demo công khai; hiện cảnh báo demo rõ ràng.
- [ ] **Bắt buộc · 03** — Hoàn tiền (`OrderFundsService`), duyệt rút tiền và giải ngân chỉ chạy trên ví mô phỏng nội bộ. Đơn COD ghi rõ là đơn demo và không gửi sang đơn vị vận chuyển thật.
- [ ] **Bắt buộc · 04** — Dữ liệu mẫu công khai (tên, SĐT, địa chỉ, ảnh, hồ sơ thẩm định) là dữ liệu dùng thử. Email OTP chỉ phục vụ xác minh/khôi phục tài khoản qua Brevo/Mailpit.

## 2. Phiên bản và cấu hình triển khai

- [ ] **Bắt buộc · 05** — Chốt commit của cả ba repo trên `main` và build từ checkout sạch. Kiểm tra `/about` và các bản vá hardening có trong artifact build.
- [ ] **Bắt buộc · 06** — Trong **từng** repo frontend, chạy `npm ci`, `npm run format:check`, `npm run lint`, `npm run test` và `npm run build` (`vite build` yêu cầu `VITE_API_BASE_URL` là `https://...` hợp lệ).
- [ ] **Bắt buộc · 07** — Build và test Backend bằng `.\mvnw.cmd -f shared\pom.xml clean install -DskipTests` rồi `.\mvnw.cmd clean verify` (Java 17+ / PostgreSQL). Dùng JAR từ lần build này để triển khai.
- [ ] **Bắt buộc · 08** — User Frontend và Admin Frontend build với `VITE_API_BASE_URL` là HTTPS origin Backend (hoặc reverse proxy cùng origin). Xác nhận tab Network REST `/api/v1/**` và WebSocket/SockJS `/chat/**` trỏ đúng môi trường.
- [ ] **Bắt buộc · 09** — Mở HTTPS trên cả ba địa chỉ. Kiểm tra tải lại `/about`, `/products/{id}`, `/chat` và `/login` của Admin (CloudFront/SPA fallback trả `index.html`, Policy Security Headers hoạt động, 0 mixed content).
- [ ] **Bắt buộc · 10** — Backend chạy profile `prod` (`ddl-auto=validate`, Redis TLS, `springdoc.api-docs.enabled=false`). `CORS_ALLOWED_ORIGINS` chỉ liệt kê HTTPS origin của User & Admin kèm `allowCredentials=true`. Không lộ secret trong Git, log hoặc bundle JS.

## 3. Tài khoản và quyền

- [ ] **Bắt buộc · 11** — Đăng ký bằng email thử, nhận OTP 6 số, `/verify-email`, đăng nhập, `/forgot-password` → `/reset-password` và đăng xuất. Thử OTP sai/hết hạn và kiểm tra Bucket4j rate limit. Admin đăng nhập được tại cổng Admin bằng `X-Moldy-Auth: admin`.
- [ ] **Bắt buộc · 12** — Trên domain triển khai, đăng nhập song song User và Admin, tải lại trang, chờ hoặc giả lập hết hạn Access Token (15 phút) rồi thử thao tác tiếp. Xác nhận **hai cookie tách biệt** `moldy_refresh` (`X-Moldy-Auth: 1`) và `moldy_admin_refresh` (`X-Moldy-Auth: admin`) xoay vòng mượt mà. Mặc định Backend đặt `SameSite=Lax` (nếu Frontend & Backend khác site, cấu hình `SECURITY_COOKIE_SAME_SITE=None` qua HTTPS).
- [ ] **Bắt buộc · 13** — Kiểm thử đúng vai trò: Guest, User, Store Owner, Store Staff (giới hạn quyền được cấp & chặn khi shop bị khóa), Appraiser (đã được gán role sau duyệt), Admin (`RequirePermission` chặn trang không thuộc quyền).

## 4. Luồng nghiệp vụ xuyên suốt

Chạy chi tiết với [checklist kiểm thử thủ công](../MANUAL-QA-CHECKLIST.md). Dùng một sản phẩm và mã đơn mẫu xuyên suốt giữa User và Admin để đối chiếu trạng thái.

- [ ] **Bắt buộc · 14** — Chủ shop upload ảnh qua S3 presigned URL (`/api/v1/files/**`) và đăng tin (tùy chọn catalog variant hoặc yêu cầu thẩm định `PENDING_APPRAISAL`) → tìm kiếm trên `/products` → Người dùng báo cáo vi phạm (`/product-reports`) → Admin xử lý `/product-reports` và kiểm tra `/audit`.
- [ ] **15** — Hai tài khoản chat qua STOMP `/chat`, trả giá Offer (`/offers`, 75%–<100%), counter/accept → kiểm tra Offer Card trong Chat + chặn voucher `OFF_010` khi checkout Offer. Mất kết nối và kết nối lại đồng bộ đúng lịch sử.
- [ ] **Bắt buộc · 16** — Đặt đơn từ giỏ (`quantity=1`, khóa giữ chỗ 15p với online) → Seller xác nhận COD / SePay thanh toán → Admin `start-shipping`, `mark-delivered`, `cod-collected` → đối chiếu `OrderFunds` (`HELD`). Tránh double-submit khi bấm tạo đơn/rút tiền.
- [ ] **Bắt buộc · 17** — Với SePay webhook (`X-SePay-Signature` HMAC hoặc `Authorization: Apikey`), thử thanh toán đúng, trễ (`LATE`), sai tiền (`AMOUNT_MISMATCH`), và phát lại event trùng (`DUPLICATE`). Đảm bảo không cộng tiền hai lần.
- [ ] **18** — Thử mở tranh chấp trước `returnDeadline` → Admin `APPROVE` (xác nhận `OrderFunds` chuyển `REFUNDED`, ví buyer được cộng tiền, đơn chuyển `REFUNDED`) hoặc `REJECT`; thử hủy lệnh rút tiền `REQUESTED` ở User và duyệt/từ chối/hoàn tất rút tiền ở Admin.
- [ ] **19** — Gửi hồ sơ chuyên gia → Admin duyệt (xác nhận cấp role `APPRAISER`) → Appraiser `DIRECT_CLAIM` / ứng tuyển / nhận mời, chat với Seller, nộp báo cáo → Seller chấp nhận (gắn `verified_appraiser_id`, tính hoa hồng) hoặc từ chối 3 lần kiểm tra cooldown 24h.
- [ ] **20** — Rà Dashboard Analytics (`DailyRevenueChart`, Seller Revenue, Buyer Price History), Users (timed lock + mở khóa + khóa liên đới shop), Stores, Danh mục (chặn xóa khi còn con/SP), Giá tham chiếu, Voucher (`voucher_redemptions` 1 lượt/user), và CSV export.
- [ ] **21** — Trên Chrome desktop và mobile `390px`, kiểm tra bàn phím, `ConfirmDialog`, thông báo `VI`/`EN` và trạng thái rỗng/lỗi.

## 5. Dữ liệu, dịch vụ và phương án quay lui

- [ ] **Bắt buộc · 22** — Có snapshot PostgreSQL; áp dụng các migration trong `deploy/sql/20261204..20261207-*.sql` trên bản sao trước rồi bật Backend với `ddl-auto=validate`. Xem [kế hoạch schema](../production-database-migration-plan.md).
- [ ] **Bắt buộc · 23** — Kiểm tra kết nối RDS (`sslmode=verify-full`), Redis SSL, Brevo, S3/SeaweedFS, và (nếu bật outbox) `notification_outbox` → SQS → `notification-lambda`.
- [ ] **Bắt buộc · 24** — Kiểm tra `journalctl` và CloudFront logs không chứa token, mật khẩu, OTP hoặc key bí mật.
- [ ] **Bắt buộc · 25** — Lưu sẵn JAR và build tĩnh bản trước để rollback khi cần. Xem [hướng dẫn EC2 của repo](ec2-systemd-deployment.md).

## 6. Kiểm tra nhanh sau deploy

- [ ] **Bắt buộc · 26** — Mở User, Admin và `/about` ở chế độ ẩn danh. Kiểm tra `GET /api/v1/categories` trả 200, `swagger-ui.html` bị chặn ở `prod`, 0 lỗi CORS/5xx.
- [ ] **Bắt buộc · 27** — Đăng nhập User, tạo đơn demo, xác nhận Admin thấy đơn trên `/orders` và `/dashboard`.
- [ ] **Bắt buộc · 28** — Rà soát nội bộ toàn đội trước khi gửi link công khai.

## Ghi kết quả

- **Mã mục** ____ · **Kết quả** ____ · **URL hoặc mã đơn mẫu** ____
- **Bước lỗi và mã lỗi** ____
- **Người xử lý và kết quả thử lại** ____
- **Quyết định mở bản demo** ____ · **Người xác nhận** ____
