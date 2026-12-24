# Checklist kiểm thử thủ công Moldy Market

Đối chiếu ngày 04/12/2026. Phạm vi gồm User Frontend, Admin Frontend và API được hai giao diện sử dụng. Các phiên bản dùng để soạn là User `2f7d73e`, Admin `eec2c99` và Backend `14d495e`.

Mở `MANUAL-QA-CHECKLIST.html` bằng Chrome hoặc Edge để tìm ca, ghi kết quả và theo dõi tiến độ.

## Cách dùng

- Đánh dấu `[x]` khi kết quả thực tế đúng như mục **Kết quả mong đợi** của từng ca. Ghi **FAIL** nếu sai, **BLOCKED** nếu thiếu điều kiện, hoặc **CHƯA CHẠY** nếu chưa thử. Khi một ca có nhiều bước, ghi bước đầu tiên bị lỗi.
- Chạy theo thứ tự **A → B → C → D → E → F → G → H**. Có thể tiếp tục các ca độc lập nếu một nhánh bị chặn.
- Dùng dữ liệu mẫu trên môi trường local hoặc test riêng. Các ca thanh toán, hoàn tiền, rút tiền và upload dùng tài khoản, giao dịch và tệp mẫu. Lưu mã đơn, mã sản phẩm và mã hồ sơ để đối chiếu giữa hai giao diện.

## Luồng kiểm thử

- **A** · Chuẩn bị (4 ca)
- **B** · Đăng ký, đăng nhập và hồ sơ (7 ca)
- **C** · Người bán và chợ (5 ca)
- **D** · Chat, trả giá và giỏ hàng (5 ca)
- **E** · Đơn hàng, thanh toán, khiếu nại và ví (9 ca)
- **F** · Thẩm định từ đăng ký đến nhận báo cáo (7 ca)
- **G** · Rà hết menu Admin (9 ca)
- **H** · Rà chung và ghi lỗi (3 ca)

## A. Chuẩn bị

- [ ] **A01 — Khởi động**

  **Bước thử**

  1. Bật Docker Desktop.
  2. Trong repo Backend chạy `docker compose up -d postgres redis mailpit` nếu các dịch vụ chưa chạy.
  3. Mở cấu hình local đang dùng của Backend và chạy ứng dụng ở cổng `8080`.
  4. Kiểm tra [OpenAPI local](http://localhost:8080/v3/api-docs) nếu Swagger được bật.
  5. Nếu Backend báo thiếu bảng với `ddl-auto=validate`, ghi BLOCKED và dùng DB test đã có schema phù hợp.

  **Kết quả mong đợi**

  - Backend phản hồi ở cổng `8080` và các dịch vụ cần cho bài test đã sẵn sàng.

- [ ] **A02 — Mở hai giao diện**

  **Bước thử**

  1. Trong repo User chạy `npm run dev -- --host localhost --port 5173 --strictPort`.
  2. Trong repo Admin chạy `npm run dev -- --host 127.0.0.1 --port 5174 --strictPort`.
  3. Mở [User](http://localhost:5173), [Admin](http://127.0.0.1:5174/login) và [Mailpit](http://localhost:8025) nếu Backend gửi SMTP local.

  **Kết quả mong đợi**

  - User và Admin mở đúng địa chỉ.
  - Mailpit mở được nếu dùng SMTP local.

- [ ] **A03 — Chuẩn bị vai trò**

  **Bước thử**

  1. Dùng hồ sơ trình duyệt riêng cho **Mua A**, **Shop B**, **Chuyên gia C** và **Admin**.
  2. Chuẩn bị thêm **Mua D** để thử cách ly dữ liệu, một **Nhân viên E** để thử quyền shop và **Shop F** cho đơn nhiều shop.
  3. Các vai trò ngoài Admin bắt đầu bằng tài khoản User đã xác minh email.
  4. Admin dùng tài khoản local đã được cấp.

  **Kết quả mong đợi**

  - Có phiên trình duyệt riêng cho từng vai trò và tài khoản mẫu để dùng cho các ca sau.

- [ ] **A04 — Đặt tên dữ liệu**

  **Bước thử**

  1. Dùng tiền tố `QA-YYYYMMDD`.
  2. Tạo sản phẩm riêng cho **COD**, **chuyển khoản**, **hủy đơn**, **thẩm định**, **kiểm duyệt** và **giữ chỗ**.
  3. Dùng thêm hai sản phẩm từ hai shop nếu thử đơn nhiều shop.
  4. Dành hai đơn đã hoàn tất để thử hai quyết định khiếu nại.
  5. Chuẩn bị ảnh mẫu và danh mục đang hoạt động.

  **Kết quả mong đợi**

  - Có dữ liệu mẫu cho các nhánh sẽ chạy và có thể nhận diện bằng tiền tố đã chọn.

## B. Đăng ký, đăng nhập và hồ sơ

- [ ] **B01 — Đăng ký User tại `/register`**

  **Bước thử**

  1. Thử email sai định dạng hoặc xác nhận mật khẩu không khớp.
  2. Sửa dữ liệu và gửi với email test mới.

  **Kết quả mong đợi**

  - trường sai được báo rõ.
  - Đăng ký hợp lệ chuyển sang xác minh email.

- [ ] **B02 — Xác minh email tại `/verify-email`**

  **Bước thử**

  1. Lấy OTP từ email test hoặc Mailpit.
  2. Thử một mã sai, dùng chức năng gửi lại nếu cần, sau đó nhập mã hợp lệ mới nhất.

  **Kết quả mong đợi**

  - mã sai bị từ chối.
  - Mã đúng kích hoạt tài khoản.
  - Có thể đăng nhập mà không cần Admin duyệt.

- [ ] **B03 — Đăng nhập User tại `/login`**

  **Bước thử**

  1. Thử mật khẩu sai rồi mật khẩu đúng.
  2. Tải lại trang đã đăng nhập, sau đó đăng xuất và mở `/orders`.

  **Kết quả mong đợi**

  - báo lỗi khi sai mật khẩu, duy trì phiên hợp lệ sau tải lại và yêu cầu đăng nhập sau khi đăng xuất.

- [ ] **B04 — Quên mật khẩu tại `/forgot-password`**

  **Bước thử**

  1. Yêu cầu OTP, đổi mật khẩu bằng mã hợp lệ, đăng nhập lại với mật khẩu mới.

  **Kết quả mong đợi**

  - mật khẩu mới dùng được và mật khẩu cũ bị từ chối.

- [ ] **B05 — Hồ sơ cá nhân**

  **Bước thử**

  1. Vào `/profile/edit`, cập nhật thông tin mẫu và ảnh đại diện nếu kho ảnh đã cấu hình.
  2. Xem `/profile` và `/account/settings` sau khi tải lại.

  **Kết quả mong đợi**

  - thông tin đã lưu hiện lại và ảnh tải được.

- [ ] **B06 — Đăng nhập Admin**

  **Bước thử**

  1. Mở `/dashboard` khi chưa có phiên, thử đăng nhập bằng tài khoản User, rồi bằng Admin.

  **Kết quả mong đợi**

  - chuyển sang login khi chưa đăng nhập, từ chối tài khoản thường, Admin vào đúng trang.
  - Đăng xuất Admin rồi kiểm tra phiên User vẫn hoạt động ở địa chỉ User đã ghi tại A02.

- [ ] **B07 — Phiên hết hạn**

  **Bước thử**

  1. Để trang Admin hoặc User mở lâu hơn thời hạn access token đang cấu hình rồi mở một trang cần quyền.

  **Kết quả mong đợi**

  - phiên được gia hạn nếu refresh cookie còn hiệu lực.
  - Khi đã đăng xuất, trang riêng tư yêu cầu đăng nhập lại.

## C. Người bán và chợ

- [ ] **C01 — Mở gian hàng**

  **Bước thử**

  1. Shop B đăng nhập và vào `/open-store`, tạo shop.
  2. Vào `/store/profile` cập nhật mô tả và địa chỉ nhận hàng.

  **Kết quả mong đợi**

  - vào được khu vực quản lý và trang công khai hiện thông tin mới sau tải lại.

- [ ] **C02 — Đăng và sửa sản phẩm**

  **Bước thử**

  1. Shop B vào `/store/products/new`, chọn danh mục, tải ảnh mẫu, điền tình trạng và giá.
  2. Lưu rồi sửa giá hoặc mô tả.
  3. Thử ẩn và hiện lại trên một bài mẫu trong danh sách sản phẩm của tài khoản hoặc của shop.

  **Kết quả mong đợi**

  - danh sách shop và chợ công khai phản ánh đúng dữ liệu và trạng thái.
  - Thử chọn biến thể chuẩn hóa (`catalogVariantKey`) để kiểm tra gợi ý trung vị giá thị trường Chợ Tốt trước khi lưu giá niêm yết (`SELLER_SET`); phần định giá tự động đã hủy bỏ khỏi phạm vi sản phẩm.

- [ ] **C03 — Quyền nhân viên**

  **Bước thử**

  1. Vào `/store/staff`, thêm E theo cách UI hỗ trợ và cấp một nhóm quyền giới hạn, ví dụ xem đơn hoặc xử lý đề nghị giá.
  2. Đăng nhập E để thử việc được cấp và một việc ngoài quyền, rồi thu quyền từ tài khoản chủ shop.

  **Kết quả mong đợi**

  - E chỉ thao tác được trong phạm vi được cấp và mất quyền sau khi thu.
  - Thử bằng tài khoản mẫu qua UI.

- [ ] **C04 — Duyệt chợ**

  **Bước thử**

  1. Mua A mở `/`, `/products`, mở một danh mục và trang shop công khai.
  2. Tìm bằng tên sản phẩm mẫu, thử từ khóa không có kết quả, lọc giá/tình trạng theo các lựa chọn UI, đổi trang nếu đủ dữ liệu.

  **Kết quả mong đợi**

  - kết quả đúng bộ lọc, trạng thái rỗng rõ ràng, mở đúng chi tiết.

- [ ] **C05 — Yêu thích và so sánh**

  **Bước thử**

  1. Mua A thêm rồi bỏ yêu thích, kiểm tra `/wishlist`.
  2. Thêm tối đa 3 sản phẩm vào so sánh rồi thử thêm sản phẩm thứ tư, bỏ một mục và thử lại.

  **Kết quả mong đợi**

  - yêu thích đồng bộ và so sánh báo đúng giới hạn.

## D. Chat, trả giá và giỏ hàng

- [ ] **D01 — Chat hai chiều**

  **Bước thử**

  1. Mua A mở chi tiết một sản phẩm và nhắn cho Shop B.
  2. Shop B mở `/chat`, trả lời.
  3. Thử gửi ảnh hoặc đính kèm sản phẩm nếu có nút.

  **Kết quả mong đợi**

  - hai bên nhận tin đúng hội thoại, trạng thái đọc và lịch sử đúng sau tải lại.

- [ ] **D02 — Thương lượng**

  **Bước thử**

  1. Mua A gửi đề nghị hợp lệ cho sản phẩm bật trả giá.
  2. Shop B xem ở `/store/offers`, trả giá lại.
  3. Mua A xem `/offers` và chấp nhận.

  **Kết quả mong đợi**

  - trạng thái, lượt phản hồi và giá mới khớp ở hai bên và trong chat.
  - Khi đặt hàng từ đề nghị đã chấp nhận, checkout dùng giá đã chốt và từ chối áp voucher cùng lúc.

- [ ] **D03 — Ca từ chối**

  **Bước thử**

  1. Với sản phẩm mẫu khác, thử giá bằng giá niêm yết hoặc ngoài khoảng cho phép, thử gửi thêm khi đang có đề nghị hoạt động, rồi thử từ chối hoặc hủy theo lượt.

  **Kết quả mong đợi**

  - UI/API từ chối dữ liệu sai và cập nhật kết quả ở cả hai bên.

- [ ] **D04 — Giỏ hàng**

  **Bước thử**

  1. Thêm một sản phẩm từ trang chi tiết, thử thêm lại cùng sản phẩm, mở `/cart`, chọn rồi bỏ chọn hoặc xóa.
  2. Nếu có Shop F, thêm sản phẩm khác shop cùng giỏ.

  **Kết quả mong đợi**

  - hàng độc bản không bị cộng trùng, tổng tiền đúng với mục đã chọn, giỏ tải lại đúng và dòng đã xóa biến mất.

- [ ] **D05 — Voucher**

  **Bước thử**

  1. Tạo voucher shop ở `/store/vouchers` và voucher toàn sàn ở Admin `/vouchers`.
  2. Trên checkout thường, thử từng mã hợp lệ riêng, thêm một mã hết hạn hoặc không đủ điều kiện.

  **Kết quả mong đợi**

  - giảm đúng số tiền theo điều kiện, mã sai có lý do và tổng tiền được tính lại.
  - Thử sửa/ngừng voucher shop nếu UI có thao tác.

## E. Đơn hàng, thanh toán, khiếu nại và ví

- [ ] **E01 — Đặt COD**

  **Bước thử**

  1. Mua A vào `/checkout`, kiểm tra địa chỉ, phí, tổng tiền rồi chọn COD.
  2. Ghi mã đơn.
  3. Shop B mở `/store/orders` và xác nhận.

  **Kết quả mong đợi**

  - cả Buyer và Shop thấy cùng mã đơn.
  - Đơn chuyển từ chờ xác nhận sang `CONFIRMED`.

- [ ] **E02 — Giao và thu COD**

  **Bước thử**

  1. Admin mở đúng mã ở `/orders`, bấm **Bắt đầu giao** → `SHIPPING`, **Đánh dấu đã giao** → `DELIVERED`, sau đó **Xác nhận đã thu COD** → `COMPLETED`.

  **Kết quả mong đợi**

  - trước khi thu, thanh toán còn chờ.
  - Sau khi thu, thanh toán thành công và có mốc thu tiền.
  - Kiểm tra Mua A, Shop B và Admin thấy trạng thái khớp.

- [ ] **E03 — Nhiều đơn chung COD**

  **Bước thử**

  1. Checkout một lần với hai sản phẩm ở hai shop, cho cả hai đơn tới trạng thái đã giao, rồi Admin chỉ thu COD cho một đơn.

  **Kết quả mong đợi**

  - đúng đơn được thu chuyển thành công.
  - Đơn kia vẫn chờ.
  - Thu nốt đơn còn lại rồi đối chiếu giao dịch chung.

- [ ] **E04 — Chuyển khoản**

  **Bước thử**

  1. Trên checkout mới, chọn chuyển khoản và kiểm tra QR, số tiền, mã giao dịch và trạng thái chờ.
  2. Nếu có môi trường thanh toán test, hoàn tất bằng giao dịch mẫu.

  **Kết quả mong đợi**

  - trang chỉ báo thành công khi Backend xác nhận, giao dịch xuất hiện ở `/transactions`.
  - Sau khi Backend xác nhận thanh toán, Admin bắt đầu giao rồi đánh dấu đã giao.
  - Đơn chuyển khoản chuyển sang `COMPLETED`.
  - Thiếu môi trường thanh toán test thì đánh BLOCKED cho phần xác nhận.

- [ ] **E05 — Hủy, hết hạn và giữ chỗ**

  **Bước thử**

  1. Với đơn riêng, hủy khi UI còn cho phép và kiểm tra sản phẩm có thể mua lại.
  2. Với một checkout riêng đang giữ chỗ, thử mua bằng Mua D.
  3. Nếu có fixture hết hạn hoặc đủ thời gian, kiểm tra sau hết hạn.

  **Kết quả mong đợi**

  - tài khoản thứ hai không thể mua hàng đang giữ chỗ.
  - Hủy/hết hạn giải phóng hàng theo trạng thái Backend.

- [ ] **E06 — Quyền và đánh giá**

  **Bước thử**

  1. Mua D thử mở trang chi tiết đơn mẫu của Mua A.
  2. Sau đó Mua A mở đúng đơn đã hoàn tất và đánh giá shop nếu có nút.

  **Kết quả mong đợi**

  - D không xem được chi tiết, A gửi đánh giá và Shop B thấy ở `/store/reviews`.

- [ ] **E07 — Khiếu nại**

  **Bước thử**

  1. Mua A mở đơn hoàn tất còn trong hạn, gửi khiếu nại kèm lý do và ảnh mẫu.
  2. Xem ở `/disputes`.
  3. Admin mở đúng hồ sơ và xem bằng chứng, nhập ghi chú để đưa quyết định.
  4. Dùng hai đơn riêng cho duyệt và từ chối.

  **Kết quả mong đợi**

  - trạng thái và ghi chú cập nhật cho các bên liên quan.
  - Đối chiếu đơn và ví trong nhánh có hoàn tiền nếu dữ liệu test hỗ trợ.

- [ ] **E08 — Ví và rút tiền**

  **Bước thử**

  1. Ghi số dư của Shop B trước và sau khi hoàn tất một đơn mẫu ở E02 hoặc E04.
  2. Đối chiếu khoản được ghi nhận với lịch sử ví và ghi riêng nếu đơn đã hoàn tất mà số dư không đổi.
  3. Dùng tài khoản test có số dư để kiểm tra rút tiền.
  4. Vào `/wallet`, xem lịch sử, thử yêu cầu vượt số dư rồi tạo yêu cầu hợp lệ với thông tin ngân hàng mẫu.
  5. Dùng yêu cầu riêng để thử hủy phía User, duyệt/hoàn tất phía Admin, từ chối và đánh dấu thất bại nếu UI cho phép.

  **Kết quả mong đợi**

  - trạng thái yêu cầu và số dư phản ánh số tiền giữ, chi hoặc hoàn tương ứng.
  - Không thực hiện chuyển tiền thật khi chạy checklist.

- [ ] **E09 — Thông báo và thống kê**

  **Bước thử**

  1. Theo dõi sự kiện đơn, trả giá và khiếu nại trên `/notifications` nếu loại sự kiện đó được cấu hình gửi.
  2. Thử đánh dấu đã đọc, xóa và khôi phục nếu nút có trên UI.
  3. Vào `/store/revenue`, đổi khoảng ngày.

  **Kết quả mong đợi**

  - thông báo gắn với đúng bản ghi, badge cập nhật và biểu đồ đổi theo khoảng đã chọn.

## F. Thẩm định từ đăng ký đến nhận báo cáo

- [ ] **F01 — Đăng ký chuyên gia**

  **Bước thử**

  1. C mở `/appraiser/profile`, nộp hồ sơ và chọn chuyên môn.
  2. Admin mở `/appraisers?status=PENDING`, bấm tên để kiểm tra nội dung rồi duyệt.
  3. C đăng nhập lại nếu cần cập nhật quyền.

  **Kết quả mong đợi**

  - hồ sơ thành `ACTIVE`, C vào được workspace và hồ sơ đủ điều kiện xuất hiện trong danh bạ.

- [ ] **F02 — Tạo yêu cầu**

  **Bước thử**

  1. Shop B dùng sản phẩm riêng để tạo yêu cầu thẩm định.
  2. Mở `/appraisals` để kiểm tra hồ sơ.

  **Kết quả mong đợi**

  - hồ sơ hiển thị đúng sản phẩm, mô tả và trạng thái.

- [ ] **F03 — Ứng tuyển hoặc mời chuyên gia**

  **Bước thử**

  1. Ca 1, C xem yêu cầu phù hợp ở workspace, ứng tuyển và Shop B chọn C.
  2. Ca 2, Shop B mời C từ danh bạ hoặc chi tiết yêu cầu, C vào cơ hội/lời mời để phản hồi.

  **Kết quả mong đợi**

  - hai bên thấy cùng phân công sau khi chấp nhận theo luồng UI.

- [ ] **F04 — Báo cáo**

  **Bước thử**

  1. C mở phân công, nhận việc nếu được yêu cầu, nhập mức định giá, nhận xét và bằng chứng mẫu rồi gửi.
  2. Shop B xem báo cáo, yêu cầu sửa trên một ca mẫu, C gửi bản mới rồi Shop B chấp nhận và thử đánh giá.

  **Kết quả mong đợi**

  - các lần gửi và quyết định có lịch sử.
  - Thông tin báo cáo và lượt đánh giá đồng bộ giữa hai vai trò.

- [ ] **F05 — Ca từ chối và đình chỉ**

  **Bước thử**

  1. Admin từ chối một hồ sơ chờ khác có lý do.
  2. Với hồ sơ `ACTIVE`, đình chỉ có lý do, thử để trống hoặc đặt thời điểm tương lai tùy ca, kiểm tra từ phía C rồi Admin khôi phục.

  **Kết quả mong đợi**

  - hồ sơ, lý do và trạng thái hiển thị đúng.
  - Khôi phục là thao tác Admin.
  - Thời điểm đình chỉ được lưu để theo dõi.

- [ ] **F06 — Ranh giới chuyên gia**

  **Bước thử**

  1. Mở workspace bằng User thường.
  2. Nếu có fixture chuyên gia đồng thời là chủ/nhân viên shop và có sản phẩm của shop đó, thử luồng ứng tuyển qua giao diện.

  **Kết quả mong đợi theo nghiệp vụ**

  - User thường không vào được workspace dành cho chuyên gia đã duyệt.
  - Không tự thẩm định hàng của mình hoặc shop có liên quan.
  - Ghi FAIL nếu môi trường cho qua ngoài quy tắc đã chốt.

- [ ] **F07 — Thu nhập chuyên gia**

  **Bước thử**

  1. Nếu có dữ liệu hoa hồng mẫu, vào `/appraiser/commissions`, mở chi tiết một dòng và đối chiếu với phân công.

  **Kết quả mong đợi**

  - đúng hồ sơ, trạng thái và giá trị Backend trả về.
  - Nếu chưa có dữ liệu, kiểm tra trạng thái rỗng và ghi phần đối soát là BLOCKED.

## G. Rà hết menu Admin

- [ ] **G01 — Dashboard**

  **Bước thử**

  1. Kiểm tra thẻ hàng chờ có số đúng, bấm từng thẻ để mở bộ lọc tương ứng.
  2. Đổi khoảng ngày của thống kê, thử khoảng không có dữ liệu và khoảng không hợp lệ.

  **Kết quả mong đợi**

  - số và biểu đồ đổi theo bộ lọc.
  - Dữ liệu bằng 0 được phân biệt với lỗi tải.
  - Đối chiếu doanh thu, ký quỹ và số liệu rút tiền với dữ liệu mẫu.

- [ ] **G02 — Người dùng**

  **Bước thử**

  1. Tìm tài khoản mẫu ở `/users`, lọc trạng thái/vai trò, mở chi tiết, khóa có lý do rồi mở khóa.
  2. Thử đăng nhập User trong lúc bị khóa và sau mở khóa.

  **Kết quả mong đợi**

  - bị khóa thì không đăng nhập được, sau mở khóa thì đăng nhập được và lịch sử ghi đúng.
  - Tài khoản chờ OTP tuân theo luồng xác minh email.

- [ ] **G03 — Gian hàng**

  **Bước thử**

  1. Tìm Shop B, lọc trạng thái, mở chi tiết và thử chặn/mở chặn sau khi đã hoàn tất các ca mua bán.

  **Kết quả mong đợi**

  - danh sách, chi tiết và các thao tác phía shop phản ánh đúng trạng thái Backend.
  - Quay lại giữ bộ lọc.

- [ ] **G04 — Kiểm duyệt sản phẩm**

  **Bước thử**

  1. Tìm sản phẩm mẫu đang `ACTIVE` chưa giữ chỗ, gỡ có lý do rồi khôi phục từ chi tiết.
  2. Thử riêng với bài đã bán, đã ẩn hoặc đang giữ chỗ.

  **Kết quả mong đợi**

  - bài hợp lệ được gỡ/khôi phục và chợ công khai cập nhật đúng.
  - Ca không hợp lệ bị chặn theo nghiệp vụ.

- [ ] **G05 — Danh mục**

  **Bước thử**

  1. Tạo danh mục cha/con mẫu, sửa tên hoặc mô tả rồi xóa danh mục con chưa được sử dụng.
  2. Thử xóa danh mục đang được sử dụng nếu có dữ liệu test phù hợp.

  **Kết quả mong đợi**

  - cây danh mục cập nhật và lỗi nghiệp vụ được báo rõ, dữ liệu liên quan không mất.

- [ ] **G06 — Giá tham chiếu**

  **Bước thử**

  1. Tạo mẫu giá, lọc theo từ khóa/danh mục, mở chi tiết, sửa giá rồi xóa mẫu.
  2. Thử giá không hợp lệ, hãng/mẫu trùng hoặc mở lại URL bản ghi đã xóa.

  **Kết quả mong đợi**

  - thao tác hợp lệ thành công.
  - Danh mục/hãng/mẫu ở form sửa theo chế độ chỉ đọc hiện tại.
  - Ghi lỗi riêng nếu ca trùng hoặc thiếu bản ghi trả lỗi chung `500`.

- [ ] **G07 — Đơn, khiếu nại và rút tiền**

  **Bước thử**

  1. Kiểm tra lại các thao tác tại E02, E07, E08.
  2. Trên ba danh sách, thử đổi bộ lọc rồi xuất CSV.

  **Kết quả mong đợi**

  - CSV khớp danh sách được lọc, mở được tiếng Việt, cột tiền và thời gian hợp lý.
  - Với đơn hàng nhiều trang, kiểm tra file gồm cả trang sau trong giới hạn xuất hiện hành.

- [ ] **G08 — Voucher toàn sàn**

  **Bước thử**

  1. Kiểm tra tạo voucher, cửa sổ nhập, điều kiện mã, phần trăm/số tiền giảm, ngày hết hạn và quota; dùng mã ở D05.

  **Kết quả mong đợi**

  - danh sách hiện đúng trạng thái và mã hoạt động ở checkout hợp lệ.
  - Sửa/ngừng voucher toàn sàn hiện chưa có thao tác Admin.

- [ ] **G09 — Hồ sơ chuyên gia**

  **Bước thử**

  1. Kiểm tra lại F01 và F05, thêm tìm hồ sơ bằng bộ lọc trạng thái và mở chi tiết từ trang 2 nếu có dữ liệu.

  **Kết quả mong đợi**

  - quay về giữ trang/bộ lọc và hồ sơ vừa đổi trạng thái xuất hiện ở tab tương ứng.

## H. Rà chung và ghi lỗi

- [ ] **H01 — URL và trạng thái lỗi**

  **Bước thử**

  1. Trên danh sách, đổi bộ lọc rồi tải lại, bấm Back, thử trang trống và một bộ lọc không hợp lệ.
  2. Khi có lỗi mạng trên môi trường test, kiểm tra nút thử lại.

  **Kết quả mong đợi**

  - URL và UI nhất quán, tải/rỗng/lỗi có thông báo riêng.

- [ ] **H02 — Màn hình nhỏ và ngôn ngữ**

  **Bước thử**

  1. Dùng Chrome ở chiều rộng khoảng 390 px và trên desktop.
  2. Thử menu, hộp thoại, form, bảng và đổi VI/EN ở các màn hình chính.

  **Kết quả mong đợi**

  - nội dung đọc được, nút thao tác bấm được, nhãn đổi đúng.
  - Bảng rộng có thể cuộn trong vùng bảng.

- [ ] **H03 — Tổng kết**

  **Bước thử**

  1. Đếm PASS / FAIL / BLOCKED / CHƯA CHẠY.
  2. Rà lại các ca FAIL có thể tái hiện.
  3. Ưu tiên lỗi không đăng nhập được, sai quyền, sai tiền hoặc sai trạng thái đơn trước lỗi hiển thị.
  4. Dọn bản ghi mẫu khi đã ghi đủ bằng chứng.

  **Kết quả mong đợi**

  - Có kết quả tổng hợp, danh sách lỗi cần xử lý và bằng chứng cho các lỗi có thể tái hiện.

## Ghi lỗi

### Mẫu ghi một lỗi

```text
Mã ca: E02
Kết quả: FAIL
Vai trò và trang: Admin /orders/<id>
Dữ liệu mẫu: mã đơn …
Bước gây lỗi: Bấm Xác nhận đã thu COD sau khi đánh dấu đã giao
Mong đợi: Đơn COMPLETED, thanh toán thành công
Thực tế: …
Tần suất: …/… lần
Bằng chứng: ảnh hoặc video, giờ xảy ra, HTTP status và mã lỗi nếu có
```

Trong Chrome, mở **F12 → Network → Fetch/XHR**, chọn request lỗi để xem **Status** và mã lỗi trong **Response**. Khi gửi bằng chứng, che OTP, mật khẩu, token, cookie và thông tin ngân hàng.
