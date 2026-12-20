# Moldy Market

**Smart C2C Second-hand Marketplace**

Moldy Market là nền tảng thương mại điện tử **C2C (Consumer-to-Consumer)** và gian hàng bán lẻ cho việc mua bán các sản phẩm đã qua sử dụng, kết hợp **thẩm định chuyên gia (Appraiser), tham chiếu giá thị trường, thương lượng giá gắn thẻ Chat thời gian thực, thanh toán SePay/COD giữ chỗ 15 phút, cơ chế ký quỹ tự động giải ngân/hoàn tiền và hệ thống quản trị tập trung**.

Dự án gồm ba repository đồng bộ trên nhánh `main`:

* **Backend (`Moldy-Market` — `d262df2`):** Spring Boot `4.1.0` / Java `17` (JDK 23) / PostgreSQL `16` / Redis `7` (Bucket4j) / AWS S3 (SeaweedFS `local-s3` ở local) / Outbox → AWS SQS → Lambda → Brevo / STOMP WebSocket `/chat`.
* **User Frontend (`Moldy-Market-User-Frontend` — `219d415`):** React `19` / Vite `8` / Tailwind CSS `4` / TanStack Query / React Router `7` / STOMP+SockJS — 21 feature modules cho Khách, Người mua, Người bán / Nhân viên gian hàng và Thẩm định viên.
* **Admin Frontend (`Moldy-Market-Admin-Frontend` — `b7b897f`):** React `19` / Vite `8` / Tailwind CSS `4` / TanStack Query / React Router `7` — 15 feature modules cho Quản trị viên tại cổng độc lập.

> **Tài liệu đối chiếu tổng hợp thay đổi từ thiết kế ban đầu:** [`docs/TONG-HOP-THAY-DOI-SO-VOI-THIET-KE-BAN-DAU.md`](./docs/TONG-HOP-THAY-DOI-SO-VOI-THIET-KE-BAN-DAU.md)  
> **Onboarding cho dev / AI:** [`CODEX_HANDOFF.md`](./CODEX_HANDOFF.md) · **Nhật ký thay đổi Backend:** [`docs/BACKEND-CHANGELOG.md`](./docs/BACKEND-CHANGELOG.md) · **Kiểm thử tổng:** `71` file test Java (Backend), `97` file / `619` tests (User FE), `30` file / `130` tests (Admin FE).

---

## 1. Phạm vi chức năng thực tế trên `main`

### 1.1 Đăng ký, Xác thực & Phân quyền RBAC
* Đăng ký bằng Email + Password + Họ tên + SĐT tùy chọn; mật khẩu mã hóa **BCrypt**; kích hoạt tài khoản qua **Email OTP 6 chữ số** (TTL 5 phút, tối đa 5 lần sai, resend giãn cách 60 giây) và hỗ trợ **Quên mật khẩu bằng Email OTP**.
* JWT Access Token (`HS256`, TTL 15 phút) chứa `{ sub, email, tokenType }`, kiểm tra DB mỗi request qua `JwtAuthenticationFilter` + `CustomUserDetailsService`.
* Refresh Token (64-byte CSPRNG, lưu SHA-256 hash trong DB, TTL 30 ngày) cấp qua **hai HttpOnly cookie tách biệt**: `moldy_refresh` (`X-Moldy-Auth: 1` cho User FE) và `moldy_admin_refresh` (`X-Moldy-Auth: admin` cho Admin FE), có xoay vòng token và phát hiện reuse revoke toàn phiên.
* 5 Role (`USER`, `APPRAISER`, `STAFF`, `ADMIN`, `OWNER`) + **37 Permission codes** nạp động (`FULL`, `CONDITIONAL`) + ủy quyền `StoreStaff` theo gian hàng (`StoreAccessGuard`, tối đa 10 nhân viên/shop).

### 1.2 Gian hàng, Danh mục, Sản phẩm & Tìm kiếm
* Mở gian hàng cá nhân (`POST /api/v1/stores`, mỗi user tối đa 1 gian hàng, tự động cấp role `OWNER`), thêm/phân quyền/sa thải nhân viên (`/api/v1/stores/my-store/staff/**`).
* Cây danh mục 2 cấp cố định (`Parent` cấp 1 → `Sub-category` cấp 2); sản phẩm bắt buộc gắn danh mục con.
* Đăng bán & quản lý sản phẩm cá nhân/shop: trạng thái `ACTIVE`, `HIDDEN`, `SOLD`, `DELETED`, `REMOVED`, `PENDING_APPRAISAL`; khóa lạc quan `@Version` (`409 COMMON_010`), giữ chỗ `reserved_checkout_id` 15 phút khi checkout online, bật/tắt `allowOffer`.
* Tìm kiếm & gợi ý từ khóa PostgreSQL Full-Text Search có chuẩn hóa tiếng Việt (`title_search`, `search_text`), bộ lọc & facets (`CATEGORY`, `CONDITION`, `PRICE`), rate-limit `/search` & `/suggest`.
* Upload ảnh/tài liệu trực tiếp lên S3/SeaweedFS qua presigned URL (`/api/v1/files/**`) có kiểm tra nội dung thực tế (magic bytes JPEG/PNG/WEBP tối đa 16MP qua ImageIO + PDF qua Apache PDFBox) và job dọn file rác `S3FileCleanupJob`.

### 1.3 Thẩm định chuyên gia (Appraiser) & Tham chiếu giá thị trường
* **Thẩm định 6 bước (`appraisal/*` & `appraiser/*`):** Trọng tâm định giá và xác thực sản phẩm. Đăng ký hồ sơ thẩm định viên → Admin duyệt (tự động cấp role `APPRAISER`) → Yêu cầu thẩm định (`AppraisalRequest`, có cơ chế cooldown 24h nếu shop từ chối 3 lần) → Ứng tuyển / Mời / Nhận thẳng `DIRECT_CLAIM` (nếu tin shop đang `PENDING_APPRAISAL`) → Giao việc & tự mở phòng chat thật (`AppraisalConversationService`) → Nộp báo cáo (`AppraisalReport`, gắn `verified_appraiser_id` lên sản phẩm khi chấp nhận) → Đánh giá 5 tiêu chí (`AppraisalReview`) → Chia hoa hồng `AppraiserCommission` (`70/30` cho `BASIC`, `75/25` cho `ADVANCED`).
* **Catalog & Bảng giá tham chiếu (`CatalogController`, `ReferencePriceController`):** Cung cấp danh sách biến thể thiết bị (`/api/v1/catalog/variants`), giá trung vị quan sát từ nguồn Chợ Tốt trong 30 ngày (`/api/v1/catalog/variants/{key}/price-references`, yêu cầu tối thiểu 5 mẫu) và bảng `reference_prices` do Admin quản lý để làm dữ liệu tham chiếu cho người bán và thẩm định viên (`AppraisalRequestService.resolveReferencePrice`). *(Ghi chú: tính năng Định giá tự động / Auto-Pricing `POST /api/pricing/auto` đã hủy bỏ khỏi phạm vi sản phẩm, mã nguồn cũ chờ dọn ở đợt sau.)*

### 1.4 Đàm phán giá (Offer) & Chat thời gian thực
* Đàm phán giá có cấu trúc (`/api/v1/offers/**`): giá đề nghị từ **75% đến <100%** giá niêm yết (`0.5` ở profile `local`), tối đa **3 lượt** người mua, hạn phản hồi **24h**, hạn đặt hàng sau khi chốt **24h** (`OfferExpirationScheduler`), chặn cộng dồn voucher (`OFF_010`).
* Chat 1-1 qua **STOMP over SockJS (`/chat`)** + REST (`/api/v1/conversations/**`): hỗ trợ tin nhắn `TEXT`, tự động đồng bộ thẻ **Offer Card** (`message.offer_id`) theo thời gian thực qua `OfferChatEventListener`, `ChatAccessPolicy` chặn chat nội bộ staff–owner cùng shop, con trỏ đánh dấu đã đọc đơn điệu theo `messageId`.

### 1.5 Giỏ hàng, Checkout, Thanh toán SePay/COD, Ký quỹ & Tranh chấp
* **Giỏ hàng single-unit (`CartController`):** Mỗi đồ cũ `quantity = 1`, chặn thêm sản phẩm của chính mình hoặc shop mình (`CART_001`).
* **Đặt hàng đa gian hàng (`CheckoutGroupController`):** Tách theo gian hàng/người bán dùng chung `CheckoutGroup` & `Payment`; `ONLINE_BANKING` tạo mã chuyển khoản `MMxxxxxxxx` + QR ngân hàng SePay và giữ chỗ 15 phút (`CheckoutExpirationScheduler`); `COD` chờ shop xác nhận.
* **SePay Webhook (`/api/v1/payment_transactions/webhook/{provider}`):** Xác thực `X-SePay-Signature` (HMAC-SHA256 + timestamp 300s) hoặc `Authorization: Apikey <key>`, đối chiếu tài khoản nhận, mã `MM[A-Z0-9]{8}` & số tiền, chống trùng theo `(provider, external_id)`.
* **Giao nhận & Ký quỹ (`Order`, `OrderFunds`):** Admin cập nhật `SHIPPING` / `DELIVERED` / `cod-collected`; `OrderCompletionScheduler` tự chuyển `COMPLETED` sau **72 giờ** kể từ khi giao + thanh toán; `OrderFundsScheduler` tự giải ngân (`HELD → CAPTURED`) vào ví người bán sau **7 ngày** hạn đổi trả (`returnDeadline`).
* **Tranh chấp & Ví:** Người mua mở tranh chấp (`/api/v1/disputes`) trước khi hết `returnDeadline`; Admin phân xử `APPROVE` tự động hoàn tiền vào ví buyer (`OrderFundsService.refundDisputedOrder`) hoặc `REJECT` giữ tiền theo luồng hoàn tất. Người dùng xem ví, lịch sử giao dịch và tạo/hủy lệnh rút tiền (`/api/v1/withdrawals`).

### 1.6 Voucher, Đánh giá, Wishlist, Báo cáo vi phạm, Analytics & Admin Portal
* **Voucher (`/api/vouchers/**`, `/api/admin/vouchers/**`, `/api/shop/vouchers/**`):** Voucher toàn sàn và voucher gian hàng; đặt trước `reserved_quantity` khi checkout online; bảng `voucher_redemptions` khóa cứng tối đa 1 lần dùng / tài khoản / mã.
* **Đánh giá & Wishlist:** Đánh giá đơn hoàn tất (`1..5` sao) kèm phản hồi từ gian hàng (`StoreReviewController`); lưu danh sách yêu thích (`WishlistController`).
* **Báo cáo & Kiểm toán (`ProductReportController`, `AdminAuditService`):** Người dùng báo cáo tin đăng vi phạm; Admin xử lý `DISMISSED` hoặc `REMOVED`; mọi thao tác nhạy cảm ghi vào `admin_audit_entries`; khóa tài khoản có thời hạn (`lockedUntil`) tự động mở qua `UserLockExpirationScheduler` và tự khóa/mở gian hàng của chủ shop tương ứng.
* **Analytics (`analytics/*`):** Thống kê toàn sàn cho Admin (`/api/v1/admin/analytics/overview`), gian hàng cho Seller (`/api/v1/analytics/seller/**`), và lịch sử biến động giá cho Buyer (`/api/v1/analytics/buyer/products/{productId}/price-history`).

---

## 2. Công nghệ & Hạ tầng

| Thành phần | Công nghệ thực tế |
| :--- | :--- |
| **Backend Core** | Java 17 target (JDK 23), Spring Boot `4.1.0`, Spring Security, Spring Data JPA / Hibernate, Spring WebSocket (STOMP + SockJS), MapStruct `1.6.3`, Lombok `1.18.36` |
| **Database & Cache** | PostgreSQL `16`, Redis `7` + Lettuce, Bucket4j `8.14.0` (Redis prod / Memory local) |
| **Storage & Async** | AWS S3 SDK `2.28.3` (SeaweedFS `4.22` profile `local-s3`), PostgreSQL Transactional Outbox → AWS SQS → AWS Lambda (`notification-lambda`) → Brevo Email API / Mailpit local |
| **Validation & Docs** | Jakarta Bean Validation, Apache PDFBox `3.0.8`, `webp-imageio 0.1.6`, Springdoc OpenAPI `3.2.0` (`local`), Spotless `2.43.0` |
| **Frontend (User & Admin)** | React `19.3.1`, Vite `8.3.5`, Tailwind CSS `4.3.4`, React Router `7.18.5`, TanStack Query `5.105.3`, Zustand `5.0.16`, React Hook Form `7.91.0` + Zod `4.6.7`, i18next `26.7.1`, Vitest `5.1.0` |

---

## 3. Khởi chạy nhanh (Local Development)

```powershell
# 1. Bật hạ tầng local (PostgreSQL 5433, Redis 6379, Mailpit 1025/8025, SeaweedFS S3 8333)
docker compose --profile local-s3 up -d

# 2. Cài module shared trước khi build Backend
.\mvnw.cmd -f shared\pom.xml clean install -DskipTests

# 3. Chạy Backend (profile local)
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"

# 4. Chạy User Frontend (http://localhost:5173)
cd "c:\Do An Tot Nghiep - frontend\Moldy-Market-User-Frontend"; npm install; npm run dev

# 5. Chạy Admin Frontend (http://127.0.0.1:5174)
cd "c:\Do An Tot Nghiep - frontend\Moldy-Market-Admin-Frontend"; npm install; npm run dev -- --host 127.0.0.1 --port 5174 --strictPort
```

---

## 4. Bản đồ tài liệu hệ thống

* [Tổng hợp thay đổi so với thiết kế ban đầu](docs/TONG-HOP-THAY-DOI-SO-VOI-THIET-KE-BAN-DAU.md)
* [Đặc tả yêu cầu hệ thống (Requirements)](docs/requirements/requirements.md)
* [Kiến trúc hệ thống mức cao (HLD)](docs/architecture/solution_architecture.md) · [Báo cáo tổng kết & Quy chuẩn](docs/architecture/architecture-and-progress-summary.md)
* [Thiết kế Cơ sở dữ liệu](docs/database/database_design.md) · [Kế hoạch Migration Production](docs/production-database-migration-plan.md)
* [Thiết kế Bảo mật](docs/security/security-design.md) · [Token Walkthrough](docs/security/token-walkthrough.md) · [RBAC Authorization](docs/security/authorization-walkthrough.md) · [Bảng phân quyền RBAC](docs/permission/MoldyMarket_Permission_Table.md)
* [Ma trận API Backend ↔ Frontend](docs/detailed-design/14-BACKEND-INTEGRATION-MATRIX.md) · [Thiết kế chi tiết các module](docs/detailed-design/) · [Sơ đồ tuần tự PlantUML](docs/PLANTUML-SEQUENCE-DIAGRAMS.md)
* [Kiến trúc & Checklist Triển khai](docs/deployment/deployment_architecture.md) · [EC2 systemd](docs/deployment/ec2-systemd-deployment.md) · [Pre-Production Checklist](docs/deployment/PRE-PRODUCTION-CHECKLIST.md) · [Security Audit Rollout](docs/deployment/security-audit-rollout.md)
* [Backend Change Log](docs/BACKEND-CHANGELOG.md) · [Codex Master Handoff](CODEX_HANDOFF.md)
