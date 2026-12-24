# Tổng hợp toàn bộ mã PlantUML Sequence Diagram đã chèn vào Đồ án

Bạn có thể copy từng khối `@startuml ... @enduml` dưới đây (hoặc copy trực tiếp từ Google Docs) dán vào [PlantUML Online Server](https://www.plantuml.com/plantuml/uml/) / VS Code PlantUML / IntelliJ PlantUML plugin để xuất ảnh PNG/SVG rồi thay vào vị trí tương ứng trong báo cáo.

---

## Phần A — 12 Sơ đồ tuần tự tại Chương 3 (Mục Sơ đồ tuần tự SD-01 đến SD-12)

### SD-01: Đăng ký, Xác minh OTP và Đăng nhập (Auth + JWT + HttpOnly Cookie)
```plantuml
@startuml
title SD-01: Đăng ký, Xác minh OTP và Đăng nhập (Auth + JWT + HttpOnly Cookie)
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Người dùng" as U
participant "AuthController" as AC
participant "AuthenticationService" as AS
participant "EmailVerificationService" as EVS
participant "RefreshTokenService" as RTS
participant "RateLimiter" as RL
database "PostgreSQL" as DB
participant "Brevo API / SMTP" as MAIL

== 1. Đăng ký tài khoản và gửi OTP ==
U -> AC : POST /api/v1/auth/register (email, password, fullName, phone)
AC -> AS : register(request, clientIp)
AS -> RL : check(REGISTER_PER_IP, clientIp)
AS -> DB : findByEmailIgnoreCase(email)
alt Email đang chờ xác minh (PENDING_VERIFICATION)
    AS --> U : 403 EMAIL_NOT_VERIFIED (AUTH_008)
else Email đã tồn tại (ACTIVE / LOCKED)
    AS --> U : 409 EMAIL_ALREADY_EXISTS
else Hợp lệ
    AS -> DB : existsByPhone(phone)
    AS -> DB : save(User status=PENDING_VERIFICATION, passwordHash)
    AS -> DB : save(UserRole role=USER), createWalletForUser(userId)
    AS -> EVS : sendInitialCode(savedUser)
    EVS -> RL : check(OTP_SEND_PER_EMAIL, email)
    EVS -> DB : save(EmailVerificationOtp codeHash, expiresAt=+5m)
    EVS -> MAIL : Gửi mã OTP 6 chữ số (Brevo HTTP hoặc SMTP)
    AS --> U : 201 Created (RegisterResponse)
end

== 2. Xác minh OTP kích hoạt tài khoản ==
U -> AC : POST /api/v1/auth/verify-email (email, code, password?)
AC -> EVS : verify(email, code, password, clientIp)
EVS -> RL : check(OTP_VERIFY_PER_IP & OTP_VERIFY_PER_EMAIL)
EVS -> DB : findByEmailForUpdate(email) [PESSIMISTIC_WRITE]
EVS -> DB : findById(userId) -> EmailVerificationOtp
alt Mã hết hạn (> 5 phút) hoặc sai >= 5 lần
    EVS --> U : 400 OTP_EXPIRED / OTP_ATTEMPTS_EXCEEDED
else Mã OTP không khớp
    EVS -> DB : otp.recordFailedAttempt() (noRollbackFor=AppException)
    EVS --> U : 400 OTP_INVALID
else Mã OTP hợp lệ
    opt Có truyền password mới
        EVS -> DB : user.setPasswordHash(encode(password))
    end
    EVS -> DB : user.setStatus(ACTIVE), delete(otp)
    AC --> U : 200 OK
end

== 3. Đăng nhập và Xoay vòng Refresh Token (Dual Portal Cookie) ==
U -> AC : POST /api/v1/auth/login (Header: X-Moldy-Auth: 1 hoặc admin)
AC -> AS : login(request, clientIp)
AS -> RL : check(LOGIN_PER_IP & LOGIN_PER_ACCOUNT)
AS -> DB : Xác thực BCrypt & kiểm tra ACTIVE / unlocked
AS -> RTS : issueToken(user) -> lưu SHA-256 tokenHash (30 ngày)
AC --> U : 200 OK (accessToken 15m + Set-Cookie: moldy_refresh / moldy_admin_refresh HttpOnly, SameSite=Lax)
@enduml
```

### SD-02: Tải tệp đa phương tiện lên S3 và Đăng bán sản phẩm (Product Listing)
```plantuml
@startuml
title SD-02: Tải tệp đa phương tiện lên S3 và Đăng bán sản phẩm (Product Listing)
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Chủ shop / Nhân viên" as U
participant "FileController" as FC
participant "S3FileStorageService" as S3S
participant "FileContentValidator" as FCV
participant "Amazon S3" as S3
participant "ProductController" as PC
participant "ProductService" as PS
participant "StoreAccessGuard" as SAG
participant "RateLimiter" as RL
database "PostgreSQL" as DB

== 1. Xin Presigned URL, tải ảnh/video lên S3 và xác nhận chữ ký byte ==
U -> FC : POST /api/v1/files/presigned-url (filename, contentType, fileSize, purpose=PRODUCT_IMAGE)
FC -> S3S : createUploadUrl(ownerId, request)
S3S -> S3S : Kiểm tra MIME (JPEG/PNG/WebP <= 10MB, MP4/WebM <= 50MB)
S3S -> DB : save(StoredFile status=PENDING)
S3S -> S3 : presignPutObject(bucket, objectKey)
FC --> U : 201 Created (fileId, uploadUrl, objectKey)
U -> S3 : PUT binary file trực tiếp lên uploadUrl
U -> FC : POST /api/v1/files/{fileId}/confirm
FC -> S3S : confirmUpload(fileId, ownerId)
S3S -> S3 : headObject() & getObject() đọc luồng kiểm tra
S3S -> FCV : validate(contentType, inputStream) [Kiểm tra magic bytes & kích thước ảnh/video]
S3S -> DB : Cập nhật StoredFile status=AVAILABLE
FC --> U : 200 OK (FileResponse)

== 2. Tạo tin đăng sản phẩm thuộc gian hàng ==
U -> PC : POST /api/v1/products (storeId, categoryId, title, price, condition, images, attributes)
PC -> PS : create(authentication, request) [@PreAuthorize PRODUCT_CREATE]
PS -> RL : check(PRODUCT_CREATE, userId) [10 lần/phút]
PS -> DB : validateProductCategory(categoryId)
opt Đăng sản phẩm cho gian hàng (storeId != null)
    PS -> SAG : requireStoreAccess(storeId, userId, PRODUCT_CREATE)
    SAG -> DB : Kiểm tra Store ACTIVE & user là OWNER hoặc STAFF có quyền PRODUCT_CREATE
end
PS -> DB : countByStoreIdAndStatusIn(ACTIVE, HIDDEN) [Giới hạn <= 1000 tin/shop]
PS -> DB : save(Product status=ACTIVE, version=0)
PC --> U : 201 Created (ProductResponse)
@enduml
```

### SD-03: Tra cứu biến thể & Giá tham chiếu thị trường hỗ trợ Đăng tin và Thẩm định (CatalogService & ReferencePrice)
```plantuml
@startuml
title SD-03: Tra cứu biến thể & Giá tham chiếu thị trường hỗ trợ Đăng tin và Thẩm định
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Người bán / Thẩm định viên" as U
participant "CatalogController" as CC
participant "CatalogService" as CS
participant "AppraisalRequestService" as ARS
database "PostgreSQL\n(catalog_* / reference_prices)" as DB

note over CC, ARS : Phân hệ Auto-Pricing đã hủy bỏ; hệ thống dùng giá thị trường Chợ Tốt\nvà bảng reference_prices làm dữ liệu tham chiếu cho Người bán & Appraiser.

U -> CC : GET /api/v1/catalog/variants?categoryId={id}
CC -> CS : variants(categoryId)
CS -> DB : JOIN catalog_variants & categories (status='ACTIVE')
CC --> U : 200 OK (List<Variant>)

U -> CC : GET /api/v1/catalog/variants/{key}/price-references
CC -> CS : priceReferences(key)
CS -> DB : Truy vấn catalog_price_observations (CHOTOT, 30 ngày, USED)
alt Đủ >= 5 mẫu quan sát
    CS --> CC : Tính medianPriceVnd & tối đa 5 sample URLs
    CC --> U : 200 OK (List<PriceReference>)
else Thiếu mẫu catalog (< 5 mẫu)
    CC --> U : 200 OK ([])
end

== Bổ trợ giá tham chiếu trong chi tiết Yêu cầu thẩm định ==
U -> ARS : GET /api/v1/appraisal-requests/{requestId}
ARS -> CS : resolveReferencePrice() ưu tiên lấy medianPriceVnd theo catalogVariantKey
opt Không có dữ liệu catalog Chợ Tốt
    ARS -> DB : Khớp brand/model từ bảng reference_prices (Admin quản lý)
end
ARS --> U : 200 OK (AppraisalRequestResponse kèm referencePrice)
@enduml
```

### SD-04: Quy trình yêu cầu thẩm định, Chọn Appraiser, Nộp báo cáo và Đánh giá
```plantuml
@startuml
title SD-04: Quy trình yêu cầu thẩm định, Chọn Appraiser, Nộp báo cáo và Đánh giá
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Người bán" as S
actor "Thẩm định viên\n(Appraiser)" as AP
participant "AppraisalRequestService" as ARS
participant "AppraisalInvitationService /\nAppraiserApplicationService" as AIS
participant "AppraisalAssignmentService" as AAS
participant "AppraisalReportService" as RPS
participant "AppraisalReviewService" as RVS
database "PostgreSQL" as DB

== 1. Tạo yêu cầu và ghép nối Thẩm định viên ==
alt Tin Store PENDING_APPRAISAL (Tự động mở & Direct Claim)
    ARS -> DB : createForPendingListing(product) -> AppraisalRequest(OPEN)
    AP -> AAS : POST /api/v1/appraisal-assignments/claim/{requestId}
    AAS -> DB : lockShop & tạo Assignment(DIRECT_CLAIM, IN_PROGRESS) + AppraisalConversationService
else Tin ACTIVE / HIDDEN (Mời trực tiếp hoặc Ứng tuyển)
    S -> ARS : POST /api/v1/appraisal-requests (create)
    ARS -> DB : save(AppraisalRequest status=OPEN)
    alt Người bán gửi lời mời trực tiếp
        S -> AIS : POST /api/v1/appraisal-requests/{id}/invitations
        AIS -> DB : save(AppraisalInvitation status=PENDING)
        AP -> AIS : PATCH /api/v1/appraisal-invitations/{id}/accept
        AIS -> AAS : createFromInvitation(invitation, appraiserId)
    else Appraiser ứng tuyển và người bán chọn
        AP -> AIS : POST /api/v1/appraisal-requests/{id}/applications
        AIS -> DB : save(AppraiserApplication status=PENDING)
        S -> AAS : POST /api/v1/appraisal-assignments/select-appraiser?requestId=...
    end
    AAS -> DB : findByIdForUpdate(requestId) + AppraisalConversationService -> conversationId
    AAS -> DB : save(AppraisalAssignment ASSIGNED), request.assign()
end
AAS --> S : 201 Created (AppraisalAssignmentResponse)

== 2. Thực hiện thẩm định và duyệt báo cáo (tối đa 3 lần từ chối) ==
AP -> AAS : PATCH /api/v1/appraisal-assignments/{id}/start
AAS -> DB : assignment.start(), request.start() -> IN_PROGRESS
loop Tối đa 3 lần bị từ chối (rejectionCount < 3)
    AP -> RPS : POST /api/v1/appraisal-reports/assignments/{id} (appraisedPrice, media)
    RPS -> DB : Khóa Assignment, save(AppraisalReport revision++, status=SUBMITTED)
    alt Người bán chấp nhận báo cáo
        S -> RPS : PATCH /api/v1/appraisal-reports/{id}/accept
        RPS -> DB : report.accept(), assignment.complete(), request.complete() -> COMPLETED
    else Người bán từ chối kèm lý do
        S -> RPS : PATCH /api/v1/appraisal-reports/{id}/reject (reason)
        RPS -> DB : report.reject(), assignment.incrementRejectionCount()
    end
end

== 3. Đánh giá chất lượng thẩm định ==
S -> RVS : POST /api/v1/appraisal-reviews/assignments/{id} (rating 1..5)
RVS -> DB : Khóa Assignment (yêu cầu COMPLETED), save(AppraisalReview)
RVS --> S : 201 Created (AppraisalReviewResponse)
@enduml
```

### SD-05: Luồng đàm phán giá sản phẩm & Đồng bộ Chat (OfferController + OfferChatEventListener)
```plantuml
@startuml
title SD-05: Luồng đàm phán giá sản phẩm & Đồng bộ Chat (OfferController + OfferChatEventListener)
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Người mua" as B
actor "Người bán / Chủ shop" as S
participant "User Frontend" as FE
participant "OfferController" as OC
participant "OfferService" as OS
participant "OfferChatEventListener" as OCEL
database "PostgreSQL" as DB

B -> FE : Nhập mức giá đề nghị trên trang chi tiết sản phẩm
FE -> OC : POST /api/v1/offers (productId, price, note?)
OC -> OS : createOffer(request) [@PreAuthorize OFFER_CREATE]
OS -> DB : Khóa Product (ACTIVE, allowOffer=true), kiểm tra giá sàn & tối đa 3 lượt
OS -> DB : Lưu Offer (status = PENDING, expiresAt = +24h, roundNumber)
OS -> OCEL : OfferEvent (AFTER_COMMIT) -> tạo Message(offerId) & push /user/queue/messages
OC --> FE : 201 Created (OfferResponse enriched)

alt Người bán chấp nhận đề nghị
    S -> OC : PATCH /api/v1/offers/{id}/accept
    OC -> OS : accept(id) -> status=ACCEPTED, acceptedExpiresAt=+24h (+1h local)
    OS -> OCEL : Cập nhật thẻ Offer qua STOMP /user/queue/messages
    OC --> S : 200 OK (Áp dụng giá thỏa thuận khi Checkout, chặn Voucher OFF_010)
else Trả giá ngược (Counter) hoặc Từ chối / Hủy / Hết hạn
    S -> OC : POST /api/v1/offers/{id}/counter hoặc PATCH /reject
    OC -> OS : supersede(counter) / reject -> cập nhật DB & phát OfferEvent
    OC --> S : 201 / 200 OK
end
@enduml
```

### SD-06: Đặt hàng giữ chỗ 15 phút, Áp dụng Voucher và Đồng bộ Webhook thanh toán SePay
```plantuml
@startuml
title SD-06: Đặt hàng giữ chỗ 15 phút, Áp dụng Voucher và Đồng bộ Webhook thanh toán SePay
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Người mua" as B
participant "CheckoutGroupController" as CGC
participant "CheckoutGroupService" as CGS
participant "VoucherService" as VS
participant "PaymentTransactionController" as PTC
participant "PaymentTransactionService" as PTS
participant "CheckoutPaymentService" as CPS
participant "CartService" as CS
database "PostgreSQL" as DB
participant "Cổng SePay" as SP

== 1. Tạo nhóm thanh toán và giữ chỗ sản phẩm đơn chiếc ==
B -> CGC : POST /api/v1/checkout-groups (orderItems, method=ONLINE_BANKING, voucherCode?)
CGC -> CGS : createCheckoutGroup(request)
CGS -> DB : Sắp xếp productIds theo UUID tăng dần -> findByIdForUpdate() [PESSIMISTIC_WRITE]
CGS -> CGS : Kiểm tra ACTIVE, chưa bị giữ chỗ (PROD_012), không tự mua hàng shop mình (ORDER_012)
CGS -> DB : save(CheckoutGroup status=PENDING_PAYMENT, expiredAt=+15m)
CGS -> DB : product.reserveForCheckout(checkoutGroupId, expiredAt=+15m)
CGS -> CGS : Tách Order theo từng cặp (sellerId, storeId), status=PENDING_PAYMENT
opt Có truyền mã giảm giá (voucherCode)
    CGS -> VS : validateAndGet(code), calculateDiscount(), distributeDiscount()
    CGS -> VS : consumeVoucher(voucher, reserveForOnline=true)
end
CGS -> DB : saveAll(orders), createPayment(paymentCode="MM"+8 ký tự, qrBankUrl)
CGS --> B : 200 OK (CheckoutResponse kèm mã QR VietQR)

== 2. Nhận Webhook chuyển khoản từ SePay và chốt đơn đồng bộ ==
B -> SP : Quét mã QR chuyển khoản ngân hàng
SP -> PTC : POST /api/v1/payment_transactions/webhook/sepay (X-SePay-Signature hoặc Apikey)
PTC -> PTC : SePayWebhookVerifier.verify(HMAC-SHA256 +/-300s hoặc Authorization: Apikey)
PTC -> PTS : process(incomingTransfer)
PTS -> DB : saveAndFlush(PaymentTransaction) [Unique(provider, external_id)]
PTS -> DB : Khóa CheckoutGroup & Payment FOR UPDATE theo đúng thứ tự
alt Khớp mã MM..., đúng số tiền, còn trong hạn 15 phút
    PTS -> DB : payment.setStatus(SUCCESSFUL), recordMatch(MATCHED)
    PTS -> CPS : publishEvent(PaymentCompletedEvent) [Đồng bộ trong cùng Transaction]
    CPS -> DB : Khóa Product FOR UPDATE -> SOLD, Order -> CONFIRMED, tạo OrderFunds(HELD)
    opt Có giữ chỗ Voucher
        CPS -> VS : finalizeReservation(voucherCode, userId)
    end
    CPS -> CS : removePurchasedItems(buyerId, productIds)
    PTC --> SP : 200 OK
else Quá hạn 15 phút hoặc đã hủy
    PTS -> DB : checkoutExpirationService.expire(), recordMatch(LATE)
    PTC --> SP : 200 OK
end
@enduml
```

### SD-07: Vận chuyển, Xác nhận đã nhận hàng, Giải ngân ví người bán và Đánh giá gian hàng
```plantuml
@startuml
title SD-07: Vận chuyển, Xác nhận đã nhận hàng, Giải ngân ví người bán và Đánh giá gian hàng
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Chủ gian hàng" as SO
actor "Admin" as AD
actor "Người mua" as B
participant "OrderController" as OC
participant "OrderService" as OS
participant "WalletService" as WS
participant "StoreReviewController /\nStoreReviewService" as SRS
database "PostgreSQL" as DB

== 1. Xác nhận đơn (COD) và cập nhật vận chuyển ==
opt Đơn hàng thanh toán COD (đang ở PENDING_CONFIRMED)
    SO -> OC : POST /api/v1/orders/seller/{orderId}/confirm
    OC -> OS : confirmOrder(orderId)
    OS -> DB : Kiểm tra đúng chủ gian hàng, chuyển Order.status = CONFIRMED
end
AD -> OC : PATCH /api/v1/orders/admin/{orderId}/start-shipping [@IsAdmin]
OC -> OS : startShipping(orderId) -> Order.status = SHIPPING, shippedAt = now
AD -> OC : PATCH /api/v1/orders/admin/{orderId}/mark-delivered [@IsAdmin]
OC -> OS : markDelivered(orderId) -> Order.status = DELIVERED, deliveredAt = now

== 2. Xác nhận hoàn tất (Buyer hoặc Auto 72h) & Giải ngân sau 7 ngày (OrderFundsScheduler) ==
alt Người mua xác nhận đã nhận hàng
    B -> OC : POST /api/v1/orders/buyer/{orderId}/confirm-received
else Quá 72 giờ kể từ deliveredAt
    OS -> OS : OrderCompletionScheduler.autoCompleteDeliveredOrders()
end
OS -> DB : lockOrder(orderId) -> Order.status = COMPLETED, returnDeadline = +7 ngày
OS -> OS : publishEvent(OrderStatusChangedEvent -> COMPLETED)

... Sau khi quá returnDeadline (+7 ngày) & không có Dispute OPEN ...
OS -> WS : OrderFundsScheduler (@Scheduled 60s) -> OrderFundsService.releaseIfDue(orderId)
WS -> DB : Kiểm tra OrderFunds(HELD) -> chuyển CAPTURED, gọi WalletService.creditSellerPayout
WS -> DB : availableBalance += sellerPayoutAmount, save(WalletTransaction idempotency="order-payout:"+orderId)

== 3. Người mua đánh giá gian hàng sau khi đơn COMPLETED ==
B -> SRS : POST /api/v1/reviews (orderId, rating 1..5, comment)
SRS -> DB : Kiểm tra chủ đơn, Order.status == COMPLETED, chưa tồn tại đánh giá
SRS -> DB : saveAndFlush(StoreReview)
SRS --> B : 201 Created (StoreReviewResponse)
@enduml
```

### SD-08: Mở khiếu nại tranh chấp và Admin phân xử hoàn tiền tự động (DisputeService)
```plantuml
@startuml
title SD-08: Mở khiếu nại tranh chấp và Admin phân xử hoàn tiền tự động (DisputeService)
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Người mua" as B
actor "Admin" as AD
participant "DisputeController" as DC
participant "DisputeService" as DS
participant "OrderFundsService" as OFS
participant "WalletService" as WS
database "PostgreSQL" as DB

== 1. Người mua gửi yêu cầu khiếu nại trong thời hạn 7 ngày ==
B -> DC : POST /api/v1/disputes (orderId, reason, description, evidenceFileIds)
DC -> DS : createDispute(request)
DS -> DB : lockOrder(orderId) -> Order
alt Order.status != COMPLETED hoặc không phải chủ đơn
    DS --> B : 400 INVALID_ORDER_STATE / 404 ORDER_NOT_EXISTED
else Instant.now() > order.returnDeadline (quá 7 ngày)
    DS --> B : 400 DISPUTE_PERIOD_EXPIRED
else Đang có tranh chấp chưa hủy
    DS --> B : 409 DISPUTE_EXISTED
else Hợp lệ
    DS -> DB : save(DisputeRequest status=OPEN) & markDisputed(orderId) [Order -> DISPUTED]
    DS --> B : 201 Created (DisputeResponse)
end

opt Người mua tự hủy khiếu nại khi đang OPEN
    B -> DC : POST /api/v1/disputes/{orderId}/cancel
    DC -> DS : cancelMyDispute(orderId) -> Order -> COMPLETED, Dispute -> CANCELLED
    DS --> B : 200 OK (DisputeResponse)
end

== 2. Admin xem xét và ra quyết định phân xử ==
AD -> DC : PATCH /api/v1/disputes/admin/{id}/review (decision, note) [DISPUTE_ADJUDICATE]
DC -> DS : giveDecisionForDispute(id, request)
alt decision == APPROVE (Chấp thuận khiếu nại của người mua)
    DS -> DB : disputeRequest.approve(adminId, note) [status -> APPROVED]
    DS -> OFS : refundDisputedOrder(orderId) [OrderFunds -> REFUNDED, Order -> REFUNDED]
    OFS -> WS : creditDisputeRefund(buyerId, orderId, orderCode, buyerPaidAmount)
    WS -> DB : idempotencyKey = "dispute-refund:" + orderId -> availableBalance += buyerPaidAmount
else decision == REJECT (Bác bỏ khiếu nại)
    DS -> DB : disputeRequest.reject(adminId, note) -> Order -> COMPLETED (chờ giải ngân)
end
DS -> DS : publishEvent(DisputeStatusChangedEvent)
DS --> AD : 200 OK (DisputeResponse)
@enduml
```

### SD-09: Yêu cầu rút tiền từ ví, Duyệt tự động và Duyệt thủ công (WithdrawalService)
```plantuml
@startuml
title SD-09: Yêu cầu rút tiền từ ví, Duyệt tự động và Duyệt thủ công (WithdrawalService)
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Người dùng" as U
actor "Admin" as AD
participant "WithdrawalController" as WC
participant "WithdrawalService" as WS
participant "PayoutService (Mock)" as PS
database "PostgreSQL" as DB

U -> WC : POST /api/v1/withdrawals (amount, bankName, bankAccountNumber, idempotencyKey)
WC -> WS : requestWithdrawal(request)
WS -> DB : findByIdempotencyKey(idempotencyKey)
alt Chưa tồn tại yêu cầu trùng khóa
    WS -> DB : findByUserIdForUpdate(callerId) -> Khóa ví [PESSIMISTIC_WRITE]
    alt availableBalance < amount
        WS --> U : 400 INSUFFICIENT_BALANCE
    else Đủ số dư khả dụng
        WS -> DB : availableBalance -= amount, pendingWithdrawBalance += amount
        WS -> DB : save(Withdrawal status=REQUESTED)
        WS -> DB : save(WalletTransaction type=WITHDRAWAL_HOLD)
    end
end

WS -> WS : checkForAutoApproval(withdrawal)\n[enabled, amount <= maxAmount, tài khoản NH đã từng rút COMPLETED,\nkhông có Escrow DISPUTED, tổng rút 24h <= maxDailyTotal]
alt Đủ điều kiện duyệt tự động
    WS -> DB : withdrawal.setStatus(PROCESSING)
    WS -> PS : initiatePayout(withdrawal)
    alt Payout SUCCESS
        WS -> DB : pendingWithdrawBalance -= amount, status=COMPLETED, ghi WITHDRAWAL_DONE
    else Payout FAILED
        WS -> DB : Hoàn lại availableBalance, status=FAILED, ghi WITHDRAWAL_REVERSE
    end
    WS --> U : 201 Created (WithdrawalResponse)
else Cần Admin duyệt thủ công
    WS --> U : 201 Created (status=REQUESTED)
    alt Người dùng tự hủy khi đang REQUESTED
        U -> WC : POST /api/v1/withdrawals/{id}/cancel
        WC -> WS : cancelMyWithdrawal(id) -> Hoàn lại availableBalance, status=CANCELLED
    else Admin phê duyệt và hoàn tất chuyển khoản
        AD -> WC : PATCH /api/v1/withdrawals/{id}/approve [@PreAuthorize ADMIN]
        WC -> WS : approve(id) -> status=PROCESSING
        AD -> WC : PATCH /api/v1/withdrawals/{id}/complete [@PreAuthorize ADMIN]
        WC -> WS : complete(id) -> pendingWithdrawBalance -= amount, status=COMPLETED, ghi WITHDRAWAL_DONE
    else Admin từ chối yêu cầu
        AD -> WC : PATCH /api/v1/withdrawals/{id}/reject (reason) [@PreAuthorize ADMIN]
        WC -> WS : reject(id, reason) -> Hoàn lại availableBalance, status=REJECTED, ghi WITHDRAWAL_REVERSE
    end
end
@enduml
```

### SD-10: Nhắn tin thời gian thực STOMP/WebSocket và Con trỏ đánh dấu đã đọc
```plantuml
@startuml
title SD-10: Nhắn tin thời gian thực STOMP/WebSocket và Con trỏ đánh dấu đã đọc
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Người gửi (A)" as A
actor "Người nhận (B)" as B
participant "ConversationController" as CC
participant "StompAuthInterceptor" as SAI
participant "ChatController" as CHC
participant "MessageService /\nConversationService" as MS
participant "ChatAccessPolicy" as CAP
participant "ChatReadNotifier" as CRN
database "PostgreSQL" as DB

== 1. Khởi tạo hoặc lấy hội thoại 1-1 ==
A -> CC : POST /api/v1/conversations (targetUserId)
CC -> MS : startOrGetConversation(currentUserId, request)
MS -> DB : findByIdForUpdate(userIds theo thứ tự UUID tăng dần)
MS -> CAP : requireCanSend(userA, userB) [Chặn tự chat & chặn nhân viên-chủ cùng shop CHAT_005]
MS -> DB : findPair(userA, userB) hoặc tạo Conversation mới (ACTIVE)
CC --> A : 200 OK (ConversationResponse kèm unreadCount, canSend)

== 2. Kết nối STOMP và gửi tin nhắn văn bản ==
A -> SAI : CONNECT /chat (Authorization: Bearer <JWT>)
SAI -> SAI : Xác thực JWT & kiểm tra tài khoản ACTIVE, gán StompPrincipal
B -> SAI : SUBSCRIBE /user/queue/messages, /user/queue/chat-reads
A -> CHC : SEND /app/conversations/{id}/send (type=TEXT, content)
SAI -> SAI : Kiểm tra lại token phiên & định dạng đường dẫn SEND
CHC -> MS : saveMessage(conversationId, senderId, request)
MS -> DB : findForMessage(conversationId) [PESSIMISTIC_WRITE]
MS -> CAP : requireCanSend(participant1, participant2)
MS -> DB : save(Message), cập nhật conversation.lastMessageAt
CHC --> B : /user/queue/messages (MessageResponse)
CHC --> A : /user/queue/messages (MessageResponse)

== 3. Đánh dấu đã đọc theo con trỏ đơn điệu ==
B -> CC : PATCH /api/v1/conversations/{id}/read (messageId)
CC -> MS : markAsRead(conversationId, userB, messageId)
MS -> DB : findForMessage(conversationId) [PESSIMISTIC_WRITE]
alt messageId > lastReadMessageId hiện tại
    MS -> DB : Cập nhật lastReadMessageId & lastReadAt
    MS -> CRN : publishEvent(ReadCommitted) [AFTER_COMMIT]
    CRN --> A : /user/queue/chat-reads (ChatReadReceipt)
    CRN --> B : /user/queue/chat-reads (ChatReadReceipt)
end
CC --> B : 204 No Content
@enduml
```

### SD-11: Thông báo PostgreSQL (In-App) + Transactional Outbox, SQS, Lambda và Brevo Email
```plantuml
@startuml
title SD-11: Thông báo PostgreSQL (In-App) + Transactional Outbox, SQS, Lambda và Brevo Email
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

participant "Domain Service" as DS
participant "NotificationEventListener" as NEL
participant "NotificationService /\nOutboxService" as NS
database "PostgreSQL\n(notifications + outbox)" as PG
participant "OutboxPublisher\n(@Scheduled 5s)" as OP
queue "Amazon SQS" as SQS
participant "NotificationHandler\n(AWS Lambda)" as LMB
database "DynamoDB\n(Idempotency)" as DDB
participant "Brevo API\n(Email)" as BRV
actor "Người dùng" as U
participant "NotificationController" as NC

== 1. Ghi In-App Notification và Outbox trong cùng giao dịch PostgreSQL ==
DS -> NEL : publishEvent(DomainEvent) [BEFORE_COMMIT]
NEL -> NS : save In-App vào notifications
opt notifications.outbox.enabled == true
    NEL -> NS : OutboxService.enqueue(NotificationEvent JSON)
    NS -> PG : INSERT notifications & notification_outbox (status=PENDING)
end

== 2. Quét Outbox và đẩy lên hàng đợi SQS ==
OP -> PG : claimBatch(batchSize=20, claimLease=2m, claimToken)
loop Từng bản ghi Outbox đã claim
    OP -> SQS : SendMessage(NotificationEvent JSON)
    alt Gửi SQS thành công
        OP -> PG : markPublished(id, claimToken)
    else Lỗi mạng / AWS
        OP -> PG : recordFailure(id, retryCount++, exponentialBackoff)
    end
end

== 3. AWS Lambda tiêu thụ SQS, kiểm tra Idempotency & gửi Brevo Email ==
SQS -> LMB : handleRequest(SQSEvent)
opt event.emailDeliveryEnabled() == true
    LMB -> DDB : claimDelivery(PK=USER#{userId}, SK=EMAIL#{id}, lease=120s)
    LMB -> BRV : POST https://api.brevo.com/v3/smtp/email
    LMB -> DDB : markDeliverySent / markDeliveryFailed
end

== 4. Người dùng truy vấn hộp thư In-App từ PostgreSQL ==
U -> NC : GET /api/v1/notifications?limit=20&token=...
NC -> PG : Truy vấn notifications theo userId & cursor
PG --> NC : Danh sách thông báo + nextToken
NC --> U : 200 OK (NotificationPageResponse)
U -> NC : PATCH /api/v1/notifications/{id}/read
NC -> PG : UPDATE notifications SET is_read=true
NC --> U : 204 No Content
@enduml
```

### SD-12: Quản lý nhân viên & Phân quyền gian hàng (StoreStaffService + StoreAccessGuard)
```plantuml
@startuml
title SD-12: Quản lý nhân viên & Phân quyền gian hàng (StoreStaffService + StoreAccessGuard)
autonumber
skinparam style strictuml
skinparam sequenceMessageAlign center

actor "Chủ gian hàng (OWNER)" as O
actor "Nhân viên (STAFF)" as ST
participant "StoreStaffController" as SSC
participant "StoreStaffService" as SSS
participant "ProductController" as PC
participant "StoreAccessGuard" as SAG
database "PostgreSQL" as DB

== 1. Chủ gian hàng thêm nhân viên và cấp quyền ủy quyền ==
O -> SSC : POST /api/v1/stores/my-store/staff (email, permissions)
SSC -> SSS : addStaff(authentication, request) [@PreAuthorize STORE_STAFF_MANAGE]
SSS -> DB : findByOwnerId(ownerId) -> Store
SSS -> DB : countByStoreId(storeId)
alt Số nhân viên >= 10
    SSS --> O : 400 STORE_STAFF_LIMIT_REACHED
else Còn hạn mức
    SSS -> DB : findByEmailIgnoreCase(email) -> User
    SSS -> SSS : Kiểm tra không phải chủ shop, ACTIVE, không phải ADMIN/APPRAISER
    SSS -> DB : existsByUserId(staffUserId) (mỗi nhân viên chỉ thuộc 1 shop)
    SSS -> SSS : validatePermissions() + tự động gắn STORE_WORKSPACE_ACCESS
    SSS -> DB : save(StoreStaff + store_staff_permissions)
    SSS -> DB : save(UserRole role=STAFF, storeId)
    SSS --> O : 200 OK (StaffResponse)
end

== 2. Nhân viên truy cập không gian gian hàng và thao tác theo quyền ==
ST -> SSC : GET /api/v1/stores/my-store/staff/me
SSC -> SSS : getMyStaffProfile(authentication) [@PreAuthorize STORE_WORKSPACE_ACCESS]
SSS -> DB : findByUserId(staffUserId)
SSS --> ST : 200 OK (StaffResponse kèm danh sách quyền ủy quyền thực tế)

ST -> PC : POST /api/v1/products (storeId, title, price, ...)
PC -> SAG : requireStoreAccess(storeId, staffUserId, PRODUCT_CREATE)
SAG -> DB : findById(storeId) -> kiểm tra StoreStatus == ACTIVE
SAG -> DB : findByStoreIdAndUserId(storeId, staffUserId)
alt Có quyền PRODUCT_CREATE trong store_staff_permissions
    SAG --> PC : Cho phép thực thi
    PC -> DB : save(Product)
    PC --> ST : 201 Created (ProductResponse)
else Không thuộc gian hàng hoặc thiếu quyền ủy quyền
    SAG --> ST : 403 STORE_ACCESS_DENIED
end
@enduml
```
