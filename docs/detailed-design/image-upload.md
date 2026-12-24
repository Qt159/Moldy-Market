# Storage Module & S3 Presigned Upload — Detailed Design

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> **Package:** `com.moldy.moldymarket.common.storage` (`FileController`, `S3FileStorageService`, `FileContentValidator`, `FileAuthorizationService`, `StoredFileStateService`, `S3FileCleanupJob`, `S3Config`, `S3Properties`)

---

## 1. Kiến trúc tổng thể

Moldy Market sử dụng luồng **Presigned URL trực tiếp tới S3** (hoặc **SeaweedFS `s3-local` cổng `8333`** ở môi trường `local-s3`) để Client tải file trực tiếp lên Object Storage mà không dồn băng thông qua JVM:

1. **Khởi tạo upload (`POST /api/v1/files/presigned-url`):** Validate metadata, rate-limit `FILE_UPLOAD_START` (30 lượt / 1 phút theo `ownerId`), tạo bản ghi `StoredFile(status = PENDING)` và ký `PutObjectPresignRequest` (hạn mặc định **5 phút**).
2. **Client `PUT` trực tiếp lên S3 / SeaweedFS** bằng `uploadUrl` với đúng header `Content-Type`.
3. **Xác nhận upload (`POST /api/v1/files/{fileId}/confirm`):**
   - Rate-limit `FILE_UPLOAD_CONFIRM` (30 lượt / 1 phút theo `ownerId`).
   - Kiểm tra `HeadObject` trên S3 (so khớp `actualSize > 0`, `actualSize == expectedFileSize`, `contentType`).
   - Đọc nội dung từ S3 qua `GetObject` vào **`FileContentValidator`** (giới hạn đồng thời bằng `Semaphore(2)` — trả `429 TOO_MANY_REQUESTS` nếu quá tải giải mã):
     - **Ảnh (`image/jpeg`, `image/png`, `image/webp`):** Kiểm tra magic bytes, giải mã thực qua `ImageIO` (bao gồm `webp-imageio` cho WebP) và chặn kích thước vượt `16_000_000` pixels (chống decompression bomb).
     - **Video (`video/mp4`, `video/webm`):** Đọc 12 byte đầu kiểm tra `ftyp` (MP4) hoặc `1A 45 DF A3` (WebM) — không nạp cả file vào RAM.
     - **PDF (`application/pdf`):** Kiểm tra bằng **Apache PDFBox** (`Loader.loadPDF`), bắt buộc `numberOfPages >= 1`.
   - Nếu hợp lệ → chuyển `StoredFile.status = AVAILABLE`; sai định dạng hoặc mismatch metadata → `REJECTED`.

---

## 2. REST API Endpoints (`/api/v1/files`)

| Method & Path | Auth / Rate Limit | Mô tả |
| :--- | :--- | :--- |
| `POST /api/v1/files/presigned-url` | Authenticated · `FILE_UPLOAD_START` (30/1m) | Cấp `PresignedUrlResponse { fileId, uploadUrl, objectKey, expiresIn }`. |
| `POST /api/v1/files/{fileId}/confirm` | Owner (`FileAuthorizationService`) · `FILE_UPLOAD_CONFIRM` (30/1m) | Verify `HeadObject` + `FileContentValidator` và chuyển `AVAILABLE`, trả `FileResponse`. |
| `GET /api/v1/files/{fileId}/view` | Endpoint chuyển hướng ổn định cho Avatar | Chỉ áp dụng cho `USER_AVATAR` (`AVAILABLE`), trả HTTP **`302 Found`** với `Location` trỏ tới presigned inline GET URL ngắn hạn. |
| `GET /api/v1/files/{fileId}/download-url` | Owner | Trả `DownloadUrlResponse { downloadUrl, expiresIn }` (`inline` cho ảnh/video, `attachment` cho PDF). |
| `DELETE /api/v1/files/{fileId}` | Owner | Kiểm tra trạng thái & lịch `deletionNotBefore`, xóa object trên S3 và cập nhật `StoredFile`. |

---

## 3. Quy tắc `FilePurpose`, Định dạng & Dung lượng tối đa

| `FilePurpose` | Ảnh (`jpg/jpeg/png/webp`, ≤ `5 MB`) | Video (`mp4/webm`, ≤ `50 MB`) | Tài liệu (`pdf`, ≤ `20 MB`) | Nơi liên kết nghiệp vụ (`validateAndLinkFiles`) |
| :--- | :---: | :---: | :---: | :--- |
| `USER_AVATAR` | ✅ | ❌ | ❌ | `UserProfile` / `GET /api/v1/files/{fileId}/view` |
| `PRODUCT_IMAGE` | ✅ | ✅ | ❌ | `Product.imageFileIds` |
| `DISPUTE_EVIDENCE` | ✅ | ✅ | ❌ | `DisputeRequest.evidenceFileIds` |
| `APPRAISAL_EVIDENCE` | ✅ | ✅ | ✅ | `AppraisalReport.mediaFileIds` |
| `APPRAISAL_REPORT` | ✅ | ✅ | ✅ | Báo cáo thẩm định PDF/media |
| `ORDER_DOCUMENT` | ✅ *(tùy luồng)* | ❌ | ✅ | Chứng từ đơn hàng |

*(Ghi chú mã nguồn: trong `S3FileStorageService.validateFile`, `MEDIA_PURPOSES` gồm `PRODUCT_IMAGE`, `DISPUTE_EVIDENCE`, `APPRAISAL_EVIDENCE`, `APPRAISAL_REPORT`; `PDF_PURPOSES` gồm `ORDER_DOCUMENT`, `APPRAISAL_EVIDENCE`, `APPRAISAL_REPORT`; `IMAGE_ONLY_PURPOSES` là `USER_AVATAR`.)*

---

## 4. Cấu hình S3 Local (SeaweedFS) & Job Dọn Rác (`S3FileCleanupJob`)

- **Local S3 Profile (`local & !prod` + `app.storage.local-s3=true`):** `S3Config` tự cấu hình `S3Client` và `S3Presigner` trỏ tới `http://127.0.0.1:8333` với `forcePathStyle(true)` và `pathStyleAccessEnabled(true)` tương thích với container `s3-local` (`chrislusf/seaweedfs:4.22`, profile `local-s3` trong `docker-compose.yml`, bucket `moldy-market-local`, CORS cho `:5173` & `:5174`).
- **`S3Properties` (`aws.s3.*`):** Validate chặt tên bucket theo chuẩn S3 (không chứa `..`, không dạng IP, độ dài `3..63`), validate `region` thuộc `Region.regions()`, `uploadExpirationMinutes` & `downloadExpirationMinutes` (mặc định `5` phút, giới hạn `1..10080`).
- **Cleanup Job (`S3FileCleanupJob`):** Bật khi `storage.cleanup.enabled=true` (`true` mặc định ở `prod`, `false` mặc định ở `application.yaml`). Chạy mỗi `${storage.cleanup.interval:1h}` để dọn upload `PENDING` quá hạn `${storage.cleanup.pending-expiration:24h}` và thử lại các bản ghi chờ xóa.
