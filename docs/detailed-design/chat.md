# Detailed Design — Realtime Chat (`chat` module)

> **Status:** IMPLEMENTED & VERIFIED (`2026-12-08`, Backend `main` `d262df2`)  
> **Package:** `com.moldy.moldymarket.chat`  
> **Transport:** REST (`/api/v1/conversations`) + STOMP over SockJS (`/chat`)

---

## 1. Architecture Summary

- **1-on-1 conversations between two user accounts** (`participant1Id`, `participant2Id`). Store-product chats always target the store's `ownerId` (`PublicStoreResponse.ownerId`), even for staff-posted listings.
- **Appraisal integration (`AppraisalConversationService`):** When an `AppraisalAssignment` is created (`DIRECT_CLAIM`, `selectAppraiser`, or `accept` invitation), `AppraisalConversationService.createConversation(sellerId, appraiserId)` invokes `ConversationService.startOrGetConversation` and persists `assignment.conversationId`.
- **Access & Business Policy (`ChatAccessPolicy`):**
  - Blocks self-chat (`CHAT_001`), inactive/missing peers (`CHAT_006`), and customer chat between a store owner and their own active staff (`CHAT_005` `CHAT_STORE_MEMBER`).
  - Historical threads between an owner and current staff remain readable (`canSend = false`, `sendBlockedReason = "CHAT_STORE_MEMBER"`).
  - Conversation creation locks both user rows in sorted UUID order (`userRepository.findByIdForUpdate`) to prevent concurrent `A→B` / `B→A` duplicate conversations.
- **Rate Limiting:** `ChatController.sendMessage` checks `RateLimitPolicy.CHAT_SEND` (**60 messages / 1 minute** per `senderId`).
- **Bounded Read Cursors:**
  - `Conversation` stores `lastReadMessageIdParticipant1`, `lastReadMessageIdParticipant2` (plus legacy timestamps).
  - `PATCH /api/v1/conversations/{id}/read` with `{ messageId }` monotonically advances only the caller's cursor under a row lock and emits a private STOMP receipt (`ChatReadNotifier`) to `/user/queue/chat-reads`.
  - Unread counts (`countUnreadForUser`) and latest message previews (`findLatestMessagesByConversationIds`) are batch-aggregated in `ConversationService.getUserConversationList`.

---

## 2. REST Endpoints (`/api/v1/conversations`)

All endpoints require `@PreAuthorize("hasAuthority('CHAT_SEND')")`:

| Method | Path | Request / Params | Response |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/conversations` | `{ targetUserId }` | `ApiResponse<ConversationResponse>` (finds existing pair or creates new). |
| `GET` | `/api/v1/conversations` | — | `ApiResponse<List<ConversationResponse>>` (includes participant names, `canSend`, `sendBlockedReason`, cursors, `unreadCount`, `lastMessageContent`). |
| `GET` | `/api/v1/conversations/{conversationId}/messages` | `?page=0&size=4` (`size` validated `1..100`, 0-based `Page`, sorted `sentAt DESC, id DESC`) | `ApiResponse<Page<MessageResponse>>` |
| `PATCH` | `/api/v1/conversations/{id}/read` | `{ messageId }` | `204 No Content` (`ResponseEntity.noContent()`), advances read cursor and notifies peer via STOMP. |

---

## 3. WebSocket / STOMP Contract (`/chat`)

- **Endpoint:** `/chat` (`WebSocketConfig`, SockJS enabled; Vite dev proxy uses regex `^/chat/(info|[0-9]{3}/)` so SPA `/chat/:conversationId` reloads still reach `index.html`). Message size limit is configured to **32 KB** (`StompAuthInterceptor` / WebSocket transport).
- **Authentication & Authorization (`StompAuthInterceptor`):**
  - `CONNECT`: Validates Bearer JWT from `Authorization` header (also resolves `CustomUserDetails` into `StompPrincipal`).
  - `SEND`: Strictly allows only `^/app/conversations/<UUID>/send$` and checks `ConversationService.isParticipant(conversationId, userId)`.
  - `SUBSCRIBE`: Strictly allows `/user/queue/messages`, `/user/queue/errors`, `/user/queue/chat-reads`, or `/topic/conversations/<UUID>` (with participant check).
- **Client → Server:** `/app/conversations/{conversationId}/send` with `SendMessageRequest { type: TEXT | IMAGE | FILE, content, attachmentUrl?, attachedProductId? }`.
- **Server → Client (User Queues):**
  - `/user/queue/messages`: `MessageResponse` delivered to both recipient and sender.
  - `/user/queue/chat-reads`: `ChatReadReceipt` on committed read-cursor advance.
  - `/user/queue/errors`: `ChatErrorResponse` (`@SendToUser(value = "/queue/errors", broadcast = false)`) sent only to the originating session on validation, `AppException`, or unexpected errors.

---

## 4. Structured Offer Cards in Chat (`OfferChatEventListener`)

`Message` includes two nullable relational links:
- `attached_product_id` (`UUID`): product context attached to a message.
- `offer_id` (`UUID`): links the message to an `Offer` entity.

`MessageResponse` exposes both `attachedProductId` and `offerId`:
```json
{
  "id": 42,
  "conversationId": "uuid",
  "senderId": "uuid",
  "type": "TEXT",
  "content": "Đề nghị trả giá 36.000.000 ₫",
  "attachment": null,
  "attachedProductId": "uuid",
  "offerId": "uuid",
  "sentAt": "2026-12-08T08:30:00Z"
}
```

### Why `type = TEXT` + `offerId != null`?
- Preserves existing PostgreSQL `message_type_check` constraint (`TEXT`, `IMAGE`, `FILE`) with zero risky DDL on existing databases.
- Populates `content` with a clean Vietnamese summary so the conversation inbox sidebar (`lastMessageContent`) displays human-readable previews automatically.
- On `OfferEvent(PENDING)` (create or counter), `OfferChatEventListener` inserts a new `Message` row with `offerId` and broadcasts it via STOMP `/user/queue/messages` to both buyer and store owner.
- On `ACCEPTED`, `REJECTED`, `CANCELLED`, or `EXPIRED`, it updates the existing `offerId` message preview and broadcasts via STOMP so both clients immediately refresh the live `ChatOfferCard` and `ChatPinnedOfferBar` without page reload.
