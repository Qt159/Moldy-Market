# Kiến trúc Chat Module (Real-time Messaging & Offer Cards)

> **Cập nhật theo mã nguồn `main`:** `2026-12-08` (`ChatController`, `ConversationController`, `StompAuthInterceptor`, `WebSocketConfig`, `ChatAccessPolicy`, `MessageService`, `OfferChatEventListener`, `ChatReadNotifier`)

---

## 1. Tổng quan

Module Chat cung cấp kênh nhắn tin 1-1 giữa các tài khoản trên Moldy Market theo mô hình **Hybrid REST + STOMP over SockJS**:
- **REST (`/api/v1/conversations`):** Khởi tạo/mở lại cuộc trò chuyện, tải Inbox (kèm tên đối phương, `canSend`, `sendBlockedReason`, con trỏ đã đọc và `unreadCount`), tải lịch sử tin nhắn, đánh dấu đã đọc (`PATCH /{id}/read`).
- **WebSocket STOMP (`/chat` SockJS):** Gửi tin nhắn thời gian thực qua `/app/conversations/{conversationId}/send` và nhận đẩy trực tiếp trên `/user/queue/messages`, `/user/queue/chat-reads`, `/user/queue/errors`.
- **Offer Card Mirroring (`OfferChatEventListener`):** Tự động ghi thẻ đề nghị giá (`Message.offerId` + `attachedProductId`, giữ `MessageType.TEXT`) vào cuộc trò chuyện giữa Buyer và Chủ gian hàng ngay sau khi Offer transaction commit (`AFTER_COMMIT`).

---

## 2. Cấu trúc DB thực tế (`Conversation` & `Message`)

- **Bảng `conversation`:** `id` (UUID), `product_id` (nullable), `participant1_id`, `participant2_id` (khóa cặp user theo thứ tự UUID tăng dần khi tạo mới tránh trùng phòng đồng thời), `status` (`ConversationStatus`: `ACTIVE`, `CLOSED`), `last_message_at`, `last_read_at_participant1`, `last_read_at_participant2`, `last_read_message_id_participant1`, `last_read_message_id_participant2`, `created_at`.
- **Bảng `message`:** `id` (`BIGSERIAL`), `conversation_id` (FK → `conversation.id`), `sender_id`, `type` (`MessageType`: `TEXT`, `IMAGE`, `FILE`), `content` (`TEXT`), `attached_product_id` (UUID), `offer_id` (UUID), `attachment_url` (500), `sent_at`.

---

## 3. Bảo mật & Chính sách STOMP (`StompAuthInterceptor` & `ChatAccessPolicy`)

![Spring Message Broker Architecture](../images/message-flow.png)

### 3.1 `WebSocketConfig` & `StompAuthInterceptor`
- Endpoint SockJS `/chat` giới hạn origin theo `${app.cors.allowed-origins}` và giới hạn kích thước khung `32 KB`.
- **Xác thực trên `CONNECT`:** Kiểm tra `Authorization: Bearer <jwt>`, tài khoản `ACTIVE`, không bị `LOCKED`, và có quyền `CHAT_SEND`. Lưu token vào session attributes và gắn `StompPrincipal(userId)`.
- **Allowlist `SEND` & `SUBSCRIBE`:**
  - `SEND`: Chỉ cho phép đích khớp `^/app/conversations/<UUID>/send$` (`AccessDeniedException` nếu gửi thẳng tới `/topic/...`).
  - `SUBSCRIBE`: Chỉ cho phép `/user/queue/messages`, `/user/queue/errors`, `/user/queue/chat-reads`, hoặc `/topic/conversations/<UUID>` nếu `conversationService.isParticipant(id, userId) == true`.
  - Mọi `SEND`/`SUBSCRIBE` đều kiểm tra lại hiệu lực JWT & trạng thái tài khoản.

### 3.2 `ChatAccessPolicy` & Bounded Read Cursors
- Chặn tự chat với chính mình (`CHAT_INVALID_PARTICIPANTS`).
- Chặn chat khách hàng nếu một hoặc hai bên không `ACTIVE` (`CHAT_006` `CHAT_PARTICIPANT_UNAVAILABLE`), hoặc nếu một bên là nhân viên `StoreStaff` và bên kia là chủ gian hàng (`ownerId`) của chính shop đó (`CHAT_005` `CHAT_STORE_MEMBER`).
- Các phòng chat cũ trước khi có chính sách hoặc của user bị khóa tự động tính động `canSend = false` kèm `sendBlockedReason` trong `ConversationResponse` mà không xóa lịch sử.
- `PATCH /api/v1/conversations/{id}/read` nhận `{ messageId }` trong khóa bi quan cuộc trò chuyện, chỉ tiến lên (monotonic), tính `unreadCount` chính xác và phát sự kiện tới `/user/queue/chat-reads` qua `ChatReadNotifier` (`AFTER_COMMIT`).

*(Chi tiết contract STOMP payload và User FE xem thêm tại [`../detailed-design/chat.md`](../detailed-design/chat.md)).*
