# Moldy Market — Requirements Document

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2` / `219d415` / `b7b897f`)
> **Ký hiệu trạng thái trong tài liệu:** `[IMPLEMENTED]` = Đã cài đặt trong mã nguồn hiện tại · `[PARTIAL]` = Đã có một phần / khác chi tiết so với dự thảo · `[DEFERRED]` = Chưa triển khai / hoãn sang giai đoạn sau (xem chi tiết tại [`TONG-HOP-THAY-DOI-SO-VOI-THIET-KE-BAN-DAU.md`](../TONG-HOP-THAY-DOI-SO-VOI-THIET-KE-BAN-DAU.md)).

---

## 1. Tổng quan dự án

**Moldy Market** là nền tảng thương mại điện tử chuyên dụng cho mua bán hàng hóa đã qua sử dụng (secondhand C2C & gian hàng bán lẻ). Hệ thống hỗ trợ người bán đăng tin nhanh kèm tham khảo giá thị trường/tự động/thẩm định chuyên gia, cho phép thương lượng giá có cấu trúc gắn thẻ Chat thời gian thực, thanh toán **SePay** hoặc **COD**, và bảo vệ hai bên bằng cơ chế ký quỹ **`OrderFunds` / `Dispute`**.

---

## 2. Actors

| Actor | Vai trò trong code (`Role`) | Mô tả thực tế |
| :--- | :--- | :--- |
| **Guest** | *(Chưa đăng nhập)* | Xem danh mục, tìm kiếm/lọc/gợi ý sản phẩm, xem chi tiết sản phẩm/shop/appraiser, xem biểu đồ giá & voucher khả dụng |
| **Normal User** | `USER` | Mua sắm (giỏ hàng, checkout, SePay/COD), thương lượng Offer, chat, báo cáo vi phạm, khiếu nại, đánh giá, đăng bán cá nhân, mở shop hoặc nộp hồ sơ Appraiser, rút tiền ví |
| **Store Owner** | `OWNER` (kèm `storeId`) | Quản lý hồ sơ gian hàng, đăng/sửa tin của shop, tạo voucher shop, quản lý nhân viên (tối đa 10 staff), xác nhận đơn COD, phản hồi đánh giá, xem thống kê doanh thu shop |
| **Store Staff** | `STAFF` (kèm `storeId`) | Đăng nhập và thao tác trong phạm vi quyền được Owner ủy quyền (`StoreStaff.permissions`: quản lý sản phẩm, yêu cầu thẩm định, xử lý/hủy đơn, xử lý offer, chat CSKH). Không mua sản phẩm của shop mình, không rút tiền ví shop |
| **Appraiser** | `APPRAISER` | Được Admin duyệt hồ sơ, xem yêu cầu thẩm định mở, ứng tuyển / nhận mời / `DIRECT_CLAIM`, chat với người bán, nộp báo cáo thẩm định, hưởng hoa hồng `70%` (`BASIC`) hoặc `75%` (`ADVANCED`) |
| **Admin** | `ADMIN` | Đăng nhập cổng quản trị riêng (`Moldy-Market-Admin-Frontend`), xem Dashboard Analytics, khóa/mở user (vĩnh viễn hoặc có thời hạn), chặn/mở shop, gỡ/khôi phục sản phẩm, xử lý báo cáo vi phạm & xem Audit Log, quản lý danh mục & giá tham chiếu, duyệt/đình chỉ Appraiser, điều phối giao hàng/thu COD, phân xử tranh chấp, duyệt rút tiền, tạo voucher toàn sàn |
| **Scheduled Workers** | *(Spring `@Scheduled`)* | 7 job nền: tự động hoàn tất đơn (72h), tự động giải ngân `OrderFunds` (sau 7 ngày đổi trả), hết hạn checkout (15p), hết hạn Offer (24h), mở khóa user hết hạn, đẩy Outbox SQS, dọn file S3 rác |

---

## 3. Functional Requirements (Đã đối chiếu mã nguồn)

### 3.1 Authentication, Session & Password Reset
| ID | Yêu cầu | Trạng thái |
| :--- | :--- | :--- |
| AUTH-01 | Đăng ký tài khoản bằng Email + Mật khẩu + Họ tên (+ SĐT tùy chọn) | `[IMPLEMENTED]` |
| AUTH-02 | Đăng nhập bằng Google OAuth 2.0 | `[DEFERRED]` (chỉ có cột `google_id`) |
| AUTH-03 | Gửi mã OTP 6 chữ số qua Email để xác minh tài khoản khi đăng ký (TTL 5p, tối đa 5 lần sai, resend sau 60s) | `[IMPLEMENTED]` |
| AUTH-04 | Hash mật khẩu bằng BCrypt trước khi lưu | `[IMPLEMENTED]` |
| AUTH-05 | Trả về Access Token JWT HS256 (15p) và Refresh Token trong HttpOnly Cookie tách riêng User (`moldy_refresh`) / Admin (`moldy_admin_refresh`) | `[IMPLEMENTED]` |
| AUTH-06 | Xác thực mọi API bảo vệ qua JWT + kiểm tra trạng thái user (`ACTIVE`, không `LOCKED`) trong DB | `[IMPLEMENTED]` |
| AUTH-07 | Tài khoản bị khóa (`LOCKED` / hết hạn chưa kích hoạt `PENDING_VERIFICATION`) bị từ chối đăng nhập (`403`) | `[IMPLEMENTED]` |
| AUTH-08 | Quên mật khẩu qua **Email OTP 6 chữ số** (`POST /api/v1/auth/forgot-password` → `/reset-password`) | `[IMPLEMENTED]` |
| AUTH-09 | Áp dụng Bucket4j Rate Limit cho login, register, OTP send/verify | `[IMPLEMENTED]` |
| AUTH-10 | Xác thực 2FA bằng OTP khi rút tiền / Admin login | `[DEFERRED]` |

### 3.2 User Profile & Bank Info
| ID | Yêu cầu | Trạng thái |
| :--- | :--- | :--- |
| PROFILE-01 | Xem/cập nhật họ tên, số điện thoại (kiểm tra trùng), địa chỉ giao hàng, ảnh đại diện (`avatarFileId` S3) | `[IMPLEMENTED]` |
| PROFILE-02 | Liên kết tên ngân hàng & số tài khoản (`bankName`, `bankAccountNumber`) | `[IMPLEMENTED]` |
| PROFILE-03 | Upload avatar trực tiếp lên S3/SeaweedFS qua presigned URL + validate magic byte | `[IMPLEMENTED]` |
| PROFILE-04 | Mã hóa AES-256-GCM thông tin ngân hàng & OTP khi đổi SĐT/ngân hàng | `[DEFERRED]` |

### 3.3 Product Listing & Catalog
| ID | Yêu cầu | Trạng thái |
| :--- | :--- | :--- |
| LISTING-01 | Đăng sản phẩm cá nhân hoặc cho gian hàng với tiêu đề, mô tả (<=2000 ký tự), danh mục con cấp 2, tình trạng, giá, ảnh S3 (`imageFileIds` hoặc URL), `attributes`, `allowOffer`, `catalogVariantKey` | `[IMPLEMENTED]` |
| LISTING-02 | Tra cứu biến thể & trung vị giá Chợ Tốt (`GET /api/v1/catalog/variants/**`) và tham chiếu giá hỗ trợ **Appraiser** *(tính năng Auto-Pricing `POST /api/pricing/auto` đã hủy bỏ khỏi phạm vi, chờ dọn code)* | `[IMPLEMENTED]` / `[CANCELLED: Auto-Pricing]` |
| LISTING-03 | Đăng bán kèm yêu cầu thẩm định (khi gửi thẩm định, sản phẩm ở trạng thái `PENDING_APPRAISAL`, bắt buộc có ảnh & mô tả) | `[IMPLEMENTED]` |
| LISTING-04 | Sửa tin (yêu cầu `version` `@Version` chống ghi đè), ẩn/hiện (`ACTIVE`/`HIDDEN`), xóa mềm (`DELETED`), chặn sửa/xóa khi đang giữ chỗ checkout (`reservedCheckoutId`) | `[IMPLEMENTED]` |
| LISTING-05 | Giới hạn tối đa 200 sản phẩm đang hoạt động/ẩn/chờ thẩm định cho tài khoản cá nhân | `[IMPLEMENTED]` |
| LISTING-06 | Bulk upload CSV/Excel và bộ lọc từ khóa cấm tự động (`app.moderation.*`) | `[DEFERRED]` |

### 3.4 Search, Discovery & Price History
| ID | Yêu cầu | Trạng thái |
| :--- | :--- | :--- |
| SEARCH-01 | Guest & User tìm kiếm theo từ khóa tiếng Việt chuẩn hóa, danh mục, khoảng giá, tình trạng, loại người bán (`STORE`/`PERSONAL`) | `[IMPLEMENTED]` |
| SEARCH-02 | Kết quả tìm kiếm phân trang có facets (`CATEGORY`, `CONDITION`, `PRICE`) và sắp xếp (`RELEVANCE`, `NEWEST`, `PRICE_ASC`, `PRICE_DESC`) | `[IMPLEMENTED]` |
| SEARCH-03 | Auto-complete gợi ý từ khóa (`/api/v1/products/suggest`) có Rate Limit | `[IMPLEMENTED]` |
| SEARCH-04 | Xem lịch sử thay đổi giá của sản phẩm (`GET /api/v1/analytics/buyer/products/{productId}/price-history`) | `[IMPLEMENTED]` |
| SEARCH-05 | Wishlist lưu sản phẩm yêu thích (`WishlistController`) | `[IMPLEMENTED]` |

### 3.5 Appraiser Workflow & Tham chiếu giá *(Auto-Pricing đã hủy bỏ)*
| ID | Yêu cầu | Trạng thái |
| :--- | :--- | :--- |
| PRICING-01 | ~~Auto-Pricing tính giá cho Điện thoại / Laptop (`OFFICIAL_VN`) dựa trên `ReferencePriceEntity` và khấu hao, tình trạng, bảo hành~~ *(Đã hủy bỏ hoàn toàn khỏi phạm vi sản phẩm — mã nguồn cũ chờ gỡ)* | `[CANCELLED]` |
| PRICING-02 | User đăng ký hồ sơ Appraiser; Admin duyệt thủ công (tự động gán role `APPRAISER`) hoặc đình chỉ/khôi phục | `[IMPLEMENTED]` |
| PRICING-03 | Quy trình 6 bước: Request → Application / Invitation / `DIRECT_CLAIM` → Assignment (mở phòng chat thật) → Report (nhiều revision) → Review 5 tiêu chí → Commission (`70%`/`75%`) | `[IMPLEMENTED]` |
| PRICING-04 | Shop bị từ chối báo cáo thẩm định 3 lần chịu cooldown 24h; sản phẩm được chấp nhận báo cáo gắn `verified_appraiser_id` | `[IMPLEMENTED]` |
| PRICING-05 | Tự động thu hồi task quá hạn 48h & chặn Appraiser mua lại sản phẩm đã thẩm định ở Checkout | `[DEFERRED]` |

### 3.6 Offer & Price Negotiation
| ID | Yêu cầu | Trạng thái |
| :--- | :--- | :--- |
| OFFER-01 | Người mua gửi đề nghị giá trong khoảng **[75%, <100%]** giá niêm yết (`0.5` ở local) nếu `allowOffer = true` | `[IMPLEMENTED]` |
| OFFER-02 | Counter-offer qua lại (tối đa **3 lượt** người mua, `Offer.supersede` kiểm tra đúng lượt bên phản hồi), Accept, Reject, Cancel | `[IMPLEMENTED]` |
| OFFER-03 | Thời hạn chờ phản hồi **24h** & thời hạn thanh toán sau Accept **24h** (`OfferExpirationScheduler`); dùng `@Version` chống race condition | `[IMPLEMENTED]` |
| OFFER-04 | Tự động áp giá Offer vào Checkout (`CheckoutGroupService`) và chặn dùng chung Voucher (`OFF_010`) | `[IMPLEMENTED]` |
| OFFER-05 | Tự động đồng bộ sự kiện Offer thành Offer Card trong cuộc trò chuyện Chat thời gian thực | `[IMPLEMENTED]` |
| OFFER-06 | Tự động từ chối (auto-reject) theo giá sàn của shop | `[DEFERRED]` |

### 3.7 Cart, Checkout, Order & Payment (SePay + COD)
| ID | Yêu cầu | Trạng thái |
| :--- | :--- | :--- |
| ORDER-01 | Giỏ hàng `quantity = 1` cho từng sản phẩm đồ cũ; chặn tự mua tin của bản thân/shop mình | `[IMPLEMENTED]` |
| ORDER-02 | Đặt hàng qua `CheckoutGroup` hỗ trợ nhiều gian hàng cùng lúc, tách đơn theo gian hàng/người bán | `[IMPLEMENTED]` |
| ORDER-03 | Thanh toán `ONLINE_BANKING` (QR + mã `MMxxxxxxxx`) giữ chỗ sản phẩm 15 phút (`CheckoutExpirationScheduler`); hỗ trợ `COD` | `[IMPLEMENTED]` |
| ORDER-04 | Webhook SePay (`/api/v1/payment_transactions/webhook/sepay`) xác thực HMAC-SHA256 hoặc `Authorization: Apikey`, đối chiếu tài khoản nhận + mã + số tiền, chống trùng `(provider, external_id)` | `[IMPLEMENTED]` |
| ORDER-05 | Vòng đời vận chuyển & xác nhận: Seller duyệt COD (`PENDING_CONFIRMED → CONFIRMED`), Admin `start-shipping`, `mark-delivered`, `cod-collected`, Buyer `confirm-received` hoặc tự hoàn tất sau **72h** (`OrderCompletionScheduler`) | `[IMPLEMENTED]` |
| ORDER-06 | Tích hợp API đối tác vận chuyển ngoài (GHN/GHTK), in PDF vận đơn & giao dịch `MEETUP` | `[DEFERRED]` |

### 3.8 Wallet, `OrderFunds` (Escrow), Withdrawal, Review & Voucher
| ID | Yêu cầu | Trạng thái |
| :--- | :--- | :--- |
| FIN-01 | Khi thanh toán/thu COD, tạo `OrderFunds` (`HELD`); sau `returnDeadline` (7 ngày kể từ lúc `COMPLETED`), `OrderFundsScheduler` giải ngân vào ví seller | `[IMPLEMENTED]` |
| FIN-02 | Buyer mở tranh chấp (`/api/v1/disputes`) trước hạn đổi trả, có thể hủy/mở lại; Admin `APPROVE` tự hoàn tiền vào ví buyer (`REFUNDED`) hoặc `REJECT` | `[IMPLEMENTED]` |
| FIN-03 | Chủ ví xem số dư, lịch sử biến động, tạo lệnh rút tiền (`idempotencyKey`, `@Version`), tự hủy khi `REQUESTED`; Admin duyệt/hoàn tất/từ chối/đánh dấu lỗi | `[IMPLEMENTED]` |
| FIN-04 | Voucher toàn sàn & voucher shop (`VoucherController`); kiểm tra hạn dùng, đơn tối thiểu, số lượng `reserved_quantity` và khóa cứng 1 lần/user (`voucher_redemptions`) | `[IMPLEMENTED]` |
| FIN-05 | Đánh giá gian hàng sau khi đơn hoàn tất (1–5 sao) và chủ/staff shop phản hồi | `[IMPLEMENTED]` |
| FIN-06 | Rút tiền định kỳ tự động & hoàn tiền một phần | `[DEFERRED]` |

### 3.9 Real-time Chat, Notifications, Moderation & Analytics
| ID | Yêu cầu | Trạng thái |
| :--- | :--- | :--- |
| COMM-01 | Chat 1-1 qua STOMP/SockJS (`/chat`), chính sách `ChatAccessPolicy` chặn chat nội bộ shop, con trỏ đã đọc theo `messageId`, hiển thị Offer Card | `[IMPLEMENTED]` |
| COMM-02 | Thông báo in-app lưu PostgreSQL `notifications` phân trang cursor; Email gửi qua `notification_outbox` → SQS → `notification-lambda` → Brevo | `[IMPLEMENTED]` |
| COMM-03 | Báo cáo tin đăng vi phạm (`ProductReportController`) → Admin xử lý `DISMISSED`/`REMOVED` & Nhật ký kiểm toán `AdminAuditController` | `[IMPLEMENTED]` |
| COMM-04 | Khóa tài khoản có thời hạn (`UserLockExpirationScheduler`) & khóa liên đới gian hàng chủ shop | `[IMPLEMENTED]` |
| COMM-05 | Thống kê Admin Analytics overview, Seller Analytics (overview/revenue/top-products), Buyer price history | `[IMPLEMENTED]` |
| COMM-06 | Mobile Push (AWS SNS), gửi ảnh trực tiếp qua WebSocket chat, thực thi `trust_points` tự động | `[DEFERRED]` |

---

## 4. Non-Functional Requirements

| Nhóm | Tiêu chí thực tế trong mã nguồn |
| :--- | :--- |
| **Security** | BCrypt password hash; JWT HS256 15p; HttpOnly refresh cookie tách User/Admin (`moldy_refresh` / `moldy_admin_refresh`) với rotation + reuse detection; CSRF header `X-Moldy-Auth`; RBAC 37 permissions + `StoreAccessGuard`; Bucket4j Rate Limit 13 policies; S3 file validation bằng ImageIO/PDFBox; Vite HTTPS guard + CSP headers + CloudFront policy. |
| **Concurrency & Consistency** | `PESSIMISTIC_WRITE` khóa sản phẩm theo thứ tự UUID khi checkout/hủy/webhook; `@Version` optimistic lock trên `Product`, `Offer`, `Order`, `Payment`, `Withdrawal`, `Voucher`, `DisputeRequest`, `Appraiser*`; PostgreSQL `FOR UPDATE SKIP LOCKED` trên `notification_outbox`; Unique constraints chống trùng webhook, voucher redemption, wishlist, application/invitation. |
| **Observability & Audit** | Bảng `admin_audit_entries` (11 action Admin), `user_status_history`, `order_status_history`, `payment_transactions.raw_payload`, `wallet_transaction.idempotency_key`. |
