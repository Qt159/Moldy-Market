# Tài liệu nghiệp vụ & thiết kế Backend — Appraiser / Appraisal

> **Dự án:** Moldy Market (`com.moldy.moldymarket`)  
> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Packages:** `com.moldy.moldymarket.appraiser`, `com.moldy.moldymarket.appraisal.{request,application,invitation,assignment,report,review}`

---

## 1. Mục tiêu & Phạm vi hiện tại

Phân hệ `appraiser` + `appraisal` quản lý hồ sơ chuyên gia thẩm định và toàn bộ vòng đời thẩm định sản phẩm trên Moldy Market:

1. **Hồ sơ chuyên gia (`appraiser` — `/api/v1/appraisers`):** Đăng ký, cập nhật, Admin xét duyệt (`PENDING` → `APPROVED` / `REJECTED`), danh mục chuyên môn (`appraiser_categories`), công khai danh sách & chi tiết chuyên gia.
2. **Yêu cầu thẩm định (`AppraisalRequest`):** Bao gồm cả yêu cầu tự động cho tin đăng `PENDING_APPRAISAL` của Store và yêu cầu do Seller chủ động tạo cho tin `ACTIVE`/`HIDDEN`.
3. **Ứng tuyển & Lời mời (`AppraiserApplication`, `AppraisalInvitation`):** Kết nối hai chiều cho luồng yêu cầu mở.
4. **Nhận việc trực tiếp (`Direct Claim`) & Phân công (`AppraisalAssignment`):** Hỗ trợ nhận việc trực tiếp cho tin `PENDING_APPRAISAL` của cửa hàng hoặc chọn từ Application / chấp nhận Invitation.
5. **Tạo hội thoại 1–1 thật (`AppraisalConversationService`):** Gọi trực tiếp `ConversationService.startOrGetConversation(sellerId, StartConversationRequest(appraiserId))` và lưu `conversationId` lên `AppraisalAssignment`.
6. **Báo cáo thẩm định & Bằng chứng (`AppraisalReport`):** Lưu lịch sử revision, đính kèm tệp qua `FileStorageService` (`FilePurpose.APPRAISAL_EVIDENCE`), kiểm tra giá ngoại lệ (`confirmOutlierPrice`), công bố tin đăng `PENDING_APPRAISAL` → `ACTIVE` kèm `verifiedAppraiserId`, hoặc áp cooldown cho gian hàng khi từ chối quá 3 lần.
7. **Đánh giá chuyên gia (`AppraisalReview`):** Seller đánh giá Appraiser sau khi hoàn tất assignment.

**Chưa triển khai trong phiên bản này:** Thanh toán phí thẩm định / chia doanh thu Appraiser qua Ví hoặc Escrow (trường `agreedFee` / `proposedFee` được lưu tham chiếu).

---

## 2. Hai luồng nghiệp vụ chính trên mã nguồn `main`

### Luồng A — Thẩm định tin `PENDING_APPRAISAL` của Store (`DIRECT_CLAIM`)
1. Khi sản phẩm thuộc Store cần thẩm định trước khi lên sàn (`ProductStatus.PENDING_APPRAISAL`), `AppraisalRequestService.createForPendingListing(product)` kiểm tra cooldown của gian hàng (`Store.isAppraisalCoolingDown`) và tự động tạo `AppraisalRequest(OPEN)`.
2. Appraiser đủ điều kiện chuyên mục (`AppraisalRequestRepository.canAppraise`) gọi `POST /api/v1/appraisal-assignments/claim/{requestId}` (`APPRAISAL_TASK_ACCEPT`).
3. `AppraisalAssignmentService.claim` tạo `AppraisalAssignment` với `sourceType = DIRECT_CLAIM`, tự động chuyển cả Request lẫn Assignment sang `IN_PROGRESS`, tạo hội thoại chat `sellerId <-> appraiserId`. Lưu ý `AppraisalRequestService.requireApplicationWorkflow` chặn ứng tuyển/mời thông thường trên tin `PENDING_APPRAISAL` (`DATA_CONFLICT`).
4. Appraiser nộp `AppraisalReport` (`POST /api/v1/appraisal-reports/assignments/{assignmentId}`):
   - Bắt buộc không được truyền cả `mediaFileIds` lẫn legacy `imageUrls`/`documentUrls` (`INVALID_REQUEST`).
   - Nếu `assessedValue > 5 * expectedPrice` hoặc `assessedValue < 0.2 * expectedPrice`, phải có `confirmOutlierPrice = true`.
   - Khi Seller gọi `PATCH /api/v1/appraisal-reports/{reportId}/accept`: Assignment → `COMPLETED`, Request → `COMPLETED`, sản phẩm gọi `listing.publishAfterAppraisal(report.getAssessedValue(), appraiserProfile.getId())` (cập nhật giá thẩm định, `verifiedAppraiserId = Appraiser.id`, `status = ACTIVE`).
   - Khi Seller gọi `PATCH /api/v1/appraisal-reports/{reportId}/reject`: tăng `rejectionCount`, đóng assignment (`CANCELLED`), gọi `Store.recordAppraisalRejection(now)` (đủ 3 lần từ chối kích hoạt cooldown 24h `APPRAISAL_SHOP_COOLDOWN`), hủy request cũ và `requeueAfterRejection` tạo request `OPEN` mới.

### Luồng B — Thẩm định tin `ACTIVE` / `HIDDEN` (Ứng tuyển / Lời mời)
1. Seller hoặc nhân viên gian hàng có quyền `APPRAISAL_REQUEST_CREATE` (kiểm tra qua `StoreAccessGuard`) tạo yêu cầu `POST /api/v1/appraisal-requests`.
2. Kết nối theo 1 trong 2 nhánh:
   - **Ứng tuyển:** Appraiser nộp đơn `POST /api/v1/appraisal-requests/{requestId}/applications`; Seller chọn qua `POST /api/v1/appraisal-assignments/select-appraiser?requestId=...` (yêu cầu `applicationId`).
   - **Mời trực tiếp:** Seller gửi lời mời `POST /api/v1/appraisal-requests/{requestId}/invitations`; Appraiser gọi `PATCH /api/v1/appraisal-invitations/{invitationId}/accept`.
3. Appraiser gọi `PATCH /api/v1/appraisal-assignments/{assignmentId}/start`, nộp `AppraisalReport`. Seller có quyền `reject` tối đa **`MAX_REJECTIONS = 3`** lần để Appraiser chỉnh sửa revision mới trong cùng assignment trước khi đạt giới hạn.
4. Khi Report được `accept`, Seller có thể gửi đánh giá qua `POST /api/v1/appraisal-reviews/assignments/{assignmentId}`.

---

## 3. Bảng tổng hợp REST API

### 3.1 Hồ sơ Appraiser (`/api/v1/appraisers` — `AppraiserController`)
- `POST /api/v1/appraisers`: Đăng ký hồ sơ chuyên gia (`USER` / đã đăng nhập).
- `GET /api/v1/appraisers/me`, `PUT /api/v1/appraisers/me`: Xem/cập nhật hồ sơ bản thân.
- `GET /api/v1/appraisers`, `GET /api/v1/appraisers/{id}`: Tra cứu danh sách/chi tiết công khai.
- `GET /api/v1/appraisers/admin/list`, `PATCH /api/v1/appraisers/{id}/approve`, `PATCH /api/v1/appraisers/{id}/reject`: Admin quản lý & duyệt hồ sơ (`USER_STORE_MANAGE`).

### 3.2 Yêu cầu thẩm định (`/api/v1/appraisal-requests` — `AppraisalRequestController`)
| Method & Path | Quyền (`@PreAuthorize`) | Mô tả |
| :--- | :--- | :--- |
| `POST /api/v1/appraisal-requests` | `APPRAISAL_REQUEST_CREATE` | Tạo yêu cầu thẩm định mới cho listing (`ACTIVE`/`HIDDEN`). |
| `GET /api/v1/appraisal-requests/{requestId}` | `APPRAISAL_REQUEST_CREATE` \| `APPRAISAL_QUEUE_VIEW` | Xem chi tiết (seller-side, appraiser đang phụ trách, hoặc request `OPEN` hợp lệ với appraiser). |
| `GET /api/v1/appraisal-requests/my-requests` | `APPRAISAL_REQUEST_CREATE` | Danh sách yêu cầu của Seller hoặc gian hàng được phân quyền (`Page`, mặc định sort `createdAt`). |
| `GET /api/v1/appraisal-requests/market/open` | `APPRAISAL_QUEUE_VIEW` | Danh sách các yêu cầu `OPEN` phù hợp chuyên mục để Appraiser ứng tuyển/claim. |
| `PATCH /api/v1/appraisal-requests/{requestId}/cancel` | `APPRAISAL_REQUEST_CREATE` | Hủy yêu cầu đang `OPEN`; nếu là `PENDING_APPRAISAL` thì đưa sản phẩm về `HIDDEN`. |

### 3.3 Ứng tuyển (`/api/v1/appraisal-requests/{requestId}/applications` & `/api/v1/appraisal-applications` — `AppraiserApplicationController`)
| Method & Path | Quyền (`@PreAuthorize`) | Mô tả |
| :--- | :--- | :--- |
| `POST /api/v1/appraisal-requests/{requestId}/applications` | `APPRAISAL_TASK_ACCEPT` | Appraiser ứng tuyển (`proposedFee`, ghi chú). |
| `GET /api/v1/appraisal-requests/{requestId}/applications` | `APPRAISAL_REQUEST_CREATE` | Seller xem các đơn ứng tuyển vào request. |
| `GET /api/v1/appraisal-applications/my-applications` | `APPRAISAL_QUEUE_VIEW` | Danh sách đơn ứng tuyển của Appraiser. |
| `GET /api/v1/appraisal-applications/{applicationId}` | `APPRAISAL_REQUEST_CREATE` \| `APPRAISAL_QUEUE_VIEW` | Chi tiết một đơn ứng tuyển. |
| `PATCH /api/v1/appraisal-applications/{applicationId}/withdraw` | `APPRAISAL_TASK_ACCEPT` | Appraiser rút đơn ứng tuyển. |

### 3.4 Lời mời (`/api/v1/appraisal-requests/{requestId}/invitations` & `/api/v1/appraisal-invitations` — `AppraisalInvitationController`)
| Method & Path | Quyền (`@PreAuthorize`) | Mô tả |
| :--- | :--- | :--- |
| `POST /api/v1/appraisal-requests/{requestId}/invitations` | `APPRAISAL_REQUEST_CREATE` | Seller gửi lời mời đến một Appraiser. |
| `GET /api/v1/appraisal-requests/{requestId}/invitations` | `APPRAISAL_REQUEST_CREATE` | Seller xem danh sách lời mời của request. |
| `GET /api/v1/appraisal-invitations/my-invitations` | `APPRAISAL_QUEUE_VIEW` | Appraiser xem các lời mời nhận được. |
| `GET /api/v1/appraisal-invitations/{invitationId}` | `APPRAISAL_REQUEST_CREATE` \| `APPRAISAL_QUEUE_VIEW` | Chi tiết lời mời. |
| `PATCH /api/v1/appraisal-invitations/{invitationId}/accept` | `APPRAISAL_TASK_ACCEPT` | Chấp nhận lời mời (tự động tạo `AppraisalAssignment`). |
| `PATCH /api/v1/appraisal-invitations/{invitationId}/reject` | `APPRAISAL_TASK_ACCEPT` | Từ chối lời mời. |
| `PATCH /api/v1/appraisal-invitations/{invitationId}/cancel` | `APPRAISAL_REQUEST_CREATE` | Seller hủy lời mời. |

### 3.5 Phân công (`/api/v1/appraisal-assignments` — `AppraisalAssignmentController`)
| Method & Path | Quyền (`@PreAuthorize`) | Mô tả |
| :--- | :--- | :--- |
| `POST /api/v1/appraisal-assignments/claim/{requestId}` | `APPRAISAL_TASK_ACCEPT` | Appraiser nhận việc trực tiếp cho tin `PENDING_APPRAISAL` của Store (`DIRECT_CLAIM`). |
| `POST /api/v1/appraisal-assignments/select-appraiser?requestId=...` | `APPRAISAL_REQUEST_CREATE` | Seller chọn 1 Application (`{ applicationId }`) để tạo Assignment. |
| `GET /api/v1/appraisal-assignments/{assignmentId}` | `APPRAISAL_REQUEST_CREATE` \| `APPRAISAL_QUEUE_VIEW` \| `APPRAISAL_TASK_ACCEPT` | Chi tiết phân công kèm hồ sơ appraiser, thông tin listing & trạng thái báo cáo mới nhất (`AppraisalAssignmentResponse`). |
| `GET /api/v1/appraisal-assignments/my-assignments` | `APPRAISAL_QUEUE_VIEW` | Danh sách phân công của Appraiser. |
| `GET /api/v1/appraisal-assignments/seller/my-assignments` | `APPRAISAL_REQUEST_CREATE` | Danh sách phân công thuộc Seller/Store. |
| `PATCH /api/v1/appraisal-assignments/{assignmentId}/start` | `APPRAISAL_TASK_ACCEPT` | Chuyển `ASSIGNED` → `IN_PROGRESS`. |
| `PATCH /api/v1/appraisal-assignments/{assignmentId}/cancel` | `APPRAISAL_REQUEST_CREATE` \| `APPRAISAL_TASK_ACCEPT` | Hủy phân công theo chính sách hủy. |

### 3.6 Báo cáo & Đánh giá (`/api/v1/appraisal-reports` & `/api/v1/appraisal-reviews`)
| Controller & Path | Quyền (`@PreAuthorize`) | Mô tả |
| :--- | :--- | :--- |
| `POST /api/v1/appraisal-reports/assignments/{assignmentId}` | `APPRAISAL_SUBMIT` | Nộp báo cáo (`description`, `conditionAssessment`, `assessedValue`, `mediaFileIds`, `confirmOutlierPrice?`). |
| `GET /api/v1/appraisal-reports/{reportId}` | `APPRAISAL_REQUEST_CREATE` \| `APPRAISAL_SUBMIT` \| `APPRAISAL_QUEUE_VIEW` | Đọc chi tiết báo cáo kèm presigned `media` URLs. |
| `GET /api/v1/appraisal-reports/assignments/{assignmentId}/history` | Như trên | Lịch sử các revision báo cáo theo thứ tự mới nhất trước. |
| `PATCH /api/v1/appraisal-reports/{reportId}/accept` | `APPRAISAL_REQUEST_CREATE` | Seller chấp nhận báo cáo (công bố sản phẩm `PENDING_APPRAISAL` nếu có). |
| `PATCH /api/v1/appraisal-reports/{reportId}/reject` | `APPRAISAL_REQUEST_CREATE` | Seller từ chối báo cáo kèm `rejectionReason`. |
| `POST /api/v1/appraisal-reviews/assignments/{assignmentId}` | `APPRAISAL_REQUEST_CREATE` | Seller đánh giá Appraiser sau hoàn tất. |
| `GET /api/v1/appraisal-reviews/assignments/{assignmentId}` | `APPRAISAL_REQUEST_CREATE` \| `APPRAISAL_QUEUE_VIEW` | Xem review của assignment. |
| `GET /api/v1/appraisal-reviews/appraisers/{appraiserId}` | Public | Xem đánh giá công khai của chuyên gia. |
| `GET /api/v1/appraisal-reviews/my-reviews` | `APPRAISAL_REQUEST_CREATE` | Danh sách review Seller đã gửi. |

---

## 4. Ràng buộc toàn vẹn dữ liệu & Định danh

- **User ID vs Appraiser ID:** Các trường `sellerId`, `appraiserId` trên `AppraisalRequest`, `AppraiserApplication`, `AppraisalInvitation`, `AppraisalAssignment`, `AppraisalReport` tham chiếu đến **`User.id`**. Riêng `Product.verifiedAppraiserId` (gán khi publish từ báo cáo `PENDING_APPRAISAL`) và field `appraiserProfileId` trong `AppraisalAssignmentResponse` tham chiếu đến **`Appraiser.id`** (`appraiserRepository.findByUserId(...)`).
- **Concurrency:** Các thao tác `claim`, `selectAppraiser`, `accept` invitation, `submit`/`accept`/`reject` report đều sử dụng pessimistic lock (`findByIdForUpdate`) trên `AppraisalRequest`, `AppraisalAssignment`, `AppraisalReport`, `Product`, và `Store`.
- **Cooldown gian hàng:** `stores.appraisal_rejections` đếm số lần reject trên tin `PENDING_APPRAISAL`; chạm mốc `3` tự động đặt `stores.appraisal_cooldown_until = now + 24h` (`APPRAISAL_SHOP_COOLDOWN`).
