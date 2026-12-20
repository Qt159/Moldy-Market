# Storage Module (`common.storage`) — Tổng quan Tích hợp

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`d262df2`)  
> Tài liệu chi tiết đầy đủ về luồng Presigned Upload, `FileContentValidator`, `FilePurpose`, cấu hình SeaweedFS `s3-local` và `S3FileCleanupJob` được chuẩn hóa tại **[detailed-design/image-upload.md](./detailed-design/image-upload.md)**.

---

## Tóm tắt nhanh cho Module Consumers

1. **Upload Flow 2 bước:** Client gọi `POST /api/v1/files/presigned-url` → `PUT` binary lên `uploadUrl` → gọi `POST /api/v1/files/{fileId}/confirm` để Backend verify `HeadObject` + `FileContentValidator` (ảnh JPEG/PNG/WebP `≤ 5 MB`, video MP4/WebM `≤ 50 MB`, PDF `≤ 20 MB`).
2. **Liên kết an toàn (`FileStorageService.validateAndLinkFiles`):** Các module nghiệp vụ (`ProductService`, `AppraisalReportService`, `DisputeService`) nhận danh sách `UUID` file đã `confirm` (`AVAILABLE`), xác minh đúng chủ sở hữu và đúng `FilePurpose` trước khi gán `linkedAt` và trả `List<MediaViewResponse>` (presigned GET URL ngắn hạn, không lưu URL hết hạn vào DB).
3. **Avatar ổn định:** Avatar người dùng dùng `GET /api/v1/files/{fileId}/view` trả `302 Found` trỏ tới presigned URL inline hợp lệ cho mục đích `USER_AVATAR`.
4. **Hạ tầng Local & Prod:**
   - Local: bật profile Docker Compose `local-s3` (`docker compose --profile local-s3 up -d`) để chạy SeaweedFS `127.0.0.1:8333`, kết hợp `app.storage.local-s3=true` trong Spring profile `local`.
   - Prod: `S3Client`/`S3Presigner` sử dụng IAM `DefaultCredentialsProvider`, `storage.cleanup.enabled=true` (mặc định prod).
