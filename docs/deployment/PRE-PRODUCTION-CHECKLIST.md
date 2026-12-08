# Checklist trước khi đưa Moldy Market lên production

Dành cho bản demo đồ án tốt nghiệp gồm **User Frontend, Admin Frontend và Backend**.
Chạy lần đầu trên staging với dữ liệu mẫu, sau đó chạy lại mục 6 trên địa chỉ production trước khi chia sẻ.

**Ngày kiểm tra** ____ · **Người kiểm tra** ____

**Commit User** ____ · **Commit Admin** ____ · **Commit Backend** ____

**URL User** ____ · **URL Admin** ____ · **URL API** ____

Tick một mục khi đã thấy kết quả mong đợi. Với mục lỗi hoặc bị chặn, ghi mã mục, URL, bước thử và mã lỗi ở cuối file. Một mục ghi **Bắt buộc** còn lỗi hoặc chưa thử thì giữ bản demo trong phạm vi nội bộ.

## 1. An toàn cho bản demo công khai

- [ ] **Bắt buộc · 01** — Mở **Về chúng tôi** từ chân trang bằng cửa sổ ẩn danh, cả trên điện thoại. Nội dung nêu rõ đây là đồ án sinh viên, đơn hàng và giao nhận là mô phỏng, dữ liệu nhập để vận hành demo không được thu thập vì mục đích thương mại.
- [ ] **Bắt buộc · 02** — Thử toàn bộ các cách vào checkout và trang thanh toán. Bản công khai chỉ dùng thanh toán thử hoặc tắt nhánh chuyển khoản thật. Không có QR, tài khoản nhận tiền hoặc hướng dẫn chuyển tiền thật; luồng từ đơn cũ cũng áp dụng quy tắc này. Hiện cảnh báo demo ngay nơi người dùng đặt đơn hoặc thanh toán.
- [ ] **Bắt buộc · 03** — Hoàn tiền, duyệt rút tiền và giải ngân khi dùng thử chỉ thay đổi dữ liệu mô phỏng. Đơn COD ghi rõ là đơn demo và không được gửi sang đơn vị vận chuyển thật.
- [ ] **Bắt buộc · 04** — Dữ liệu mẫu có thể xem công khai gồm tên, số điện thoại, địa chỉ, ảnh và hồ sơ thẩm định đều là dữ liệu dùng thử. Email phục vụ xác minh/khôi phục tài khoản như mô tả, không có tích hợp quảng cáo hoặc thu thập dữ liệu thương mại trái với nội dung trang giới thiệu.

## 2. Phiên bản và cấu hình triển khai

- [ ] **Bắt buộc · 05** — Chốt commit của cả ba repo và build từ đúng bộ commit đó trên checkout sạch. Kiểm tra `/about` và các thay đổi đã duyệt có trong artifact. Ghi phiên bản để truy ngược log và phục hồi khi cần.
- [ ] **Bắt buộc · 06** — Trong **từng** repo frontend, chạy `npm ci`, `npm run test` và `npm run build`. Build đã chạy lint qua `prebuild`. Rà các cảnh báo build và kiểm tra định dạng phần thay đổi.
- [ ] **Bắt buộc · 07** — Build và test Backend bằng `mvn -f shared/pom.xml clean install -DskipTests` rồi `mvn clean verify` trên Java 17, với các dịch vụ kiểm thử đã sẵn sàng. Dùng JAR từ lần build này để triển khai.
- [ ] **Bắt buộc · 08** — User Frontend build với `VITE_API_BASE_URL` là origin HTTPS của Backend, ví dụ `https://api.example.com`. Admin gọi đúng Backend qua biến này hoặc reverse proxy cùng origin đã được kiểm tra. Trong tab Network, xác nhận request REST và kết nối chat trỏ đúng môi trường. `API_PROXY_TARGET` trong Vite chỉ phục vụ local.
- [ ] **Bắt buộc · 09** — Mở HTTPS trên cả ba địa chỉ. Dán và tải lại `/about`, một trang sản phẩm, một trang chat và `/login` của Admin. Route SPA nhận `index.html`; API, SockJS và tài nguyên tĩnh vẫn được phục vụ bởi đúng nơi. Không có lỗi chứng chỉ hay mixed content.
- [ ] **Bắt buộc · 10** — Backend dùng profile `prod`. CORS chỉ cho phép các origin User/Admin cần dùng, giữ credential khi có cookie. Kiểm tra bí mật được cấp ở server, không có trong Git, log hoặc bundle frontend. Swagger và endpoint dành cho dev được tắt hoặc giới hạn truy cập theo cấu hình triển khai.

## 3. Tài khoản và quyền

- [ ] **Bắt buộc · 11** — Đăng ký bằng email thử, nhận OTP, kích hoạt, đăng nhập, đặt lại mật khẩu và đăng xuất. Thử cả OTP sai/hết hạn và kiểm tra giới hạn gửi lại. Tài khoản Admin đã cấp vào được bằng URL Admin thật.
- [ ] **Bắt buộc · 12** — Trên domain triển khai, đăng nhập ở User và Admin, tải lại trang, để access token hết hạn rồi thử thao tác tiếp. Refresh cookie phải theo đúng thiết kế, phiên tiếp tục hoặc yêu cầu đăng nhập lại đúng trạng thái. Cookie hiện dùng `SameSite=Strict`; kiểm tra kỹ nếu giao diện và API khác site. Đăng xuất xong thì các trang có quyền yêu cầu đăng nhập lại.
- [ ] **Bắt buộc · 13** — Dùng tài khoản khách, người mua, chủ shop, nhân viên, chuyên gia và Admin để thử đúng vai trò. Người dùng thường bị từ chối truy cập Admin; người mua chỉ thấy đơn/chat của mình; nhân viên chỉ thao tác trong shop và quyền được cấp. Kiểm tra kết quả từ Backend cùng với giao diện.

## 4. Luồng nghiệp vụ xuyên suốt

Chạy chi tiết với [checklist kiểm thử thủ công](../MANUAL-QA-CHECKLIST.md). Dùng một sản phẩm và mã đơn mẫu xuyên suốt giữa User và Admin để đối chiếu trạng thái.

- [ ] **Bắt buộc · 14** — Chủ shop đăng sản phẩm có ảnh → khách tìm theo tên/danh mục và mở chi tiết → Admin kiểm duyệt sản phẩm → User thấy đúng trạng thái. Thử lại ô tìm kiếm danh mục trên màn hình nhỏ và kiểm tra ảnh tải từ môi trường triển khai.
- [ ] **15** — Hai tài khoản chat, gửi ảnh, trả giá và chấp nhận đề nghị. Người mua vào checkout với giá đã chốt. Khi mất và có lại kết nối, tin nhắn mới được nhận lại đúng luồng, không nhân đôi.
- [ ] **Bắt buộc · 16** — Người mua đặt đơn demo từ giỏ → shop cập nhật trạng thái → Admin và User thấy cùng mã đơn, tổng tiền và trạng thái. Bấm gửi hai lần chỉ tạo một đơn hợp lệ. Với món hàng duy nhất, lượt giữ chỗ hoặc đơn thứ hai được xử lý đúng khi hai người cùng mua.
- [ ] **Bắt buộc · 17** — Với phương thức thanh toán thử được bật, chạy thành công, thất bại/hết hạn và hủy. Nếu có webhook thử, phát lại cùng sự kiện rồi đối chiếu đơn, giao dịch và số dư. Một sự kiện chỉ được ghi nhận một lần.
- [ ] **18** — Thử hủy đơn, khiếu nại, hoàn tiền và rút tiền bằng dữ liệu demo. Đối chiếu tổng tiền, trạng thái và lịch sử từ hai giao diện. Thao tác cần xác nhận hiển thị đúng đối tượng và số tiền; nút Hủy không ghi thay đổi.
- [ ] **19** — Gửi hồ sơ chuyên gia → Admin duyệt hoặc từ chối → thử yêu cầu thẩm định và xem kết quả. Tài khoản còn chờ duyệt chưa có quyền thao tác của chuyên gia.
- [ ] **20** — Rà Dashboard, Users, Stores, Danh mục, Voucher, Báo cáo sản phẩm và Nhật ký Admin trên cấu hình triển khai. Kiểm tra bộ lọc, phân trang và trạng thái rỗng/lỗi. Thao tác xóa danh mục có con hoặc còn sản phẩm được chặn theo quy tắc hiện hành.
- [ ] **21** — Trên Chrome và một trình duyệt điện thoại, thử form đăng nhập, tìm kiếm, checkout và hộp xác nhận bằng bàn phím/chạm. Kiểm tra focus, nút Hủy, màn hình tải, thử lại khi lỗi và nội dung VI/EN trên các trang công khai.

## 5. Dữ liệu, dịch vụ và phương án quay lui

- [ ] **Bắt buộc · 22** — Có snapshot PostgreSQL và đã thử khôi phục vào DB riêng. So sánh schema, áp dụng các thay đổi đã rà trên bản sao rồi khởi động Backend với `ddl-auto=validate`. Kiểm tra các bảng, constraint và dữ liệu cho đơn hàng/thanh toán trước khi áp dụng lên DB đích. Xem [kế hoạch schema](../production-database-migration-plan.md).
- [ ] **Bắt buộc · 23** — Kiểm tra kết nối PostgreSQL/RDS, Redis, email, S3 và thông báo theo cấu hình đã bật. Thử upload và tải ảnh riêng tư bằng tài khoản đúng quyền. Chỉ bật notification outbox sau khi thử xử lý thông báo thành công và nhánh lỗi/retry của hạ tầng được dùng.
- [ ] **Bắt buộc · 24** — Ghi người phụ trách, nơi xem log Backend/Frontend và cách xác nhận dịch vụ sẵn sàng. Nếu mở báo lỗi cho frontend, kiểm tra một lỗi thử xuất hiện đúng môi trường và log không chứa token, mật khẩu, OTP hay dữ liệu cá nhân nhạy cảm.
- [ ] **Bắt buộc · 25** — Có sẵn JAR và artifact frontend của bản trước nếu đã từng triển khai. Chốt cách tạm đóng demo và cách phục hồi ứng dụng khi lỗi; nếu có thay đổi schema, xác nhận phiên bản cũ tương thích hoặc có kế hoạch phục hồi dữ liệu đã thử. Xem [hướng dẫn EC2 của repo](ec2-systemd-deployment.md) nếu triển khai Backend bằng systemd.

## 6. Kiểm tra nhanh sau deploy

- [ ] **Bắt buộc · 26** — Mở User, Admin và `/about` bằng cửa sổ ẩn danh. Danh sách danh mục tải được và Backend có phản hồi qua `GET /api/v1/categories`. Kiểm tra log lúc khởi động, lỗi CORS, 401/403 bất thường và lỗi 5xx.
- [ ] **Bắt buộc · 27** — Dùng tài khoản mẫu để đăng nhập User, tìm một sản phẩm, đặt một đơn demo và xác nhận Admin nhìn thấy. Kiểm tra lại cảnh báo demo và xác nhận QR hoặc thông tin nhận tiền thật không xuất hiện.
- [ ] **Bắt buộc · 28** — Nhóm thử bản triển khai nội bộ trước khi chia sẻ đường dẫn. Nếu có lỗi quyền truy cập, giao dịch thật ngoài ý muốn, sai trạng thái đơn/số dư hoặc API lỗi liên tục, đóng quyền truy cập công khai và dùng phương án quay lui đã chốt.

## Ghi kết quả

- **Mã mục** ____ · **Kết quả** ____ · **URL hoặc mã đơn mẫu** ____
- **Bước lỗi và mã lỗi** ____
- **Người xử lý và kết quả thử lại** ____
- **Quyết định mở bản demo** ____ · **Người xác nhận** ____
