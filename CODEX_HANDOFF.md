# Moldy Market — Master Codex Onboarding & Handoff Guide

> **Purpose:** Single-read master context for Codex (or any AI coding agent) to immediately understand the entire 3-repository **Moldy Market** platform, its verified architecture, business invariants, API/UI contracts, security hardening, known quirks, and verification commands.
>
> **Snapshot Date:** `2026-12-08`
> **Project Owner:** Chu (prefers concise Vietnamese replies with English technical terms; English code, JSDoc, comments, and commit messages).

---

## 1. Repository Map & Local Workspace

Moldy Market is a 3-repository C2C/B2C secondhand & authenticatable marketplace with escrow (`OrderFunds` + `EscrowHold`), price negotiation (`Offer`), real-time Chat + Offer cards, 6-step Appraisals + Commissions, Disputes, Moderation/Audit, Analytics, and a secured Admin Portal.

| Repo | Local Path | Remote (`origin/main`) | Verified `main` HEAD | Dev Port / Proxy |
| :--- | :--- | :--- | :--- | :--- |
| **Backend** | `c:\Do An Tot Nghiep` | `https://github.com/Qt159/Moldy-Market` | `d262df2` | `:8080` (Swagger `/swagger-ui.html` only in `local` profile) |
| **User Frontend** | `c:\Do An Tot Nghiep - frontend\Moldy-Market-User-Frontend` | `https://github.com/Chu0701/Moldy-Market-User-Frontend` | `219d415` | Vite `:5173` (proxies `/api` & SockJS `^/chat/(info\|[0-9]{3}/)` → `:8080`) |
| **Admin Frontend** | `c:\Do An Tot Nghiep - frontend\Moldy-Market-Admin-Frontend` | `https://github.com/Chu0701/Moldy-Market-Admin-Frontend` | `b7b897f` | Vite `:5174` (`strictPort`, proxies `/api` → `:8080`) |

### Important Repo Layout Quirks
- **Frontend nested doc directories:** Both Frontend repos store git-tracked docs inside a same-named nested folder:
  - User FE docs: `Moldy-Market-User-Frontend/docs/` (`01`–`15`, `SHARED-BASELINE.md`, historical audits & learning notes).
  - User FE agent guide & skills: `user/AGENTS.md` and `user/.agents/skills/`.
  - Admin FE docs: `Moldy-Market-Admin-Frontend/docs/` (`01`–`15`, `HANDOFF-ADMIN-FRONTEND.md`).
  - Admin FE agent guide & skills: `admin/AGENTS.md` and `admin/.agents/skills/`.
  - Actual React source code lives at `<repo-root>/src/`, `package.json`, `vite.config.js`.
- **Untracked local items (DO NOT STAGE / DELETE):**
  - Backend: `docs/detailed-design/vbook-1.1.7-win-x64.msi` (~156.5 MB, exceeds GitHub 100 MB limit!), `.checkout-integration-backup-*/`, `.idea/`.
  - Admin FE: `.vitest/` cache directory.
  - Always stage explicit file paths (`git add <file1> <file2>`); never `git add -A` in Backend.

---

## 2. Tech Stack & Hard Engineering Rules

### 2.1 Backend (`c:\Do An Tot Nghiep`)
- **Stack:** Spring Boot `4.1.0`, `java.version=17` target (compiled JDK 23), PostgreSQL `16` + Hibernate JPA (`open-in-view: false`; `ddl-auto: update` in `local`, **`validate`** in `prod`), Redis `7` + Lettuce + Bucket4j `8.14.0`, Spring Security + JWT (`jjwt 0.12.6`) + dual HttpOnly refresh cookies, Spring WebSocket STOMP (`/chat` SockJS), AWS SDK v2 `2.28.3` (S3 presigned URL 5 min + SQS), PostgreSQL `notifications` + `notification_outbox` → SQS → `notification-lambda` → Brevo, Apache PDFBox `3.0.8` + `webp-imageio 0.1.6`, MapStruct `1.6.3`, Lombok `1.18.36`, Springdoc OpenAPI `3.2.0` (`local`), Spotless `2.43.0`.
- **Multi-module Build Order:** `shared/` (`com.moldy.shared.notification`) is added via `build-helper-maven-plugin` during `generate-sources`, AND `notification-lambda/` depends on `shared`. When building cleanly from scratch or for `notification-lambda`, run `.\mvnw.cmd -f shared\pom.xml clean install -DskipTests` first.
- **Response Envelope:** Nearly all REST endpoints return `ApiResponse<T>`:
  ```json
  { "success": true, "code": "SUCCESS", "message": "...", "data": { ... }, "timestamp": "..." }
  ```
  Exceptions returning raw payloads: `FileController` (`/api/v1/files/**`), `AppraiserCommissionController` (`/api/v1/appraiser/commissions/**`), `PaymentTransactionController` (`/api/v1/payment_transactions/webhook/{provider}`), `TestController` (`/api/v1/test/protected`), and `204 No Content` endpoints.
- **Hard JPA / Schema Rules (`ddl-auto: validate` in `prod`, `update` in `local`):**
  1. Adding a `NOT NULL` column to an existing JPA entity requires both `@Column(nullable = false, columnDefinition = "... default ...")` AND a matching reviewed SQL migration script under `deploy/sql/`.
  2. Never add new enum constants that break PostgreSQL check constraints (e.g., `Message.type` stays `TEXT` while `offerId` carries Offer Chat cards) without matching `ALTER TABLE ... DROP/ADD CONSTRAINT` SQL.
- **Authorization Rules:**
  - Controller methods enforce `@PreAuthorize("hasAuthority('...')")` / `hasRole('ADMIN')` via `PermissionConstants`.
  - Store-scoped resources delegate to `StoreAccessGuard` (checks active store ownership or `StoreStaff` membership with required delegated permission).

### 2.2 User Frontend & Admin Frontend
- **Stack:** React `19.3.1`, Vite `8.3.5`, Tailwind CSS `4.3.4`, TanStack Query `5.105.3`, React Router `7.18.5`, Axios `1.21.0`, React Hook Form `7.91.0` + Zod `4.6.7`, Zustand `5.0.16`, i18next `26.7.1` (`vi` default + `en`), Lucide React `1.67.0`, Radix UI / shadcn, Vitest `5.1.0` + RTL, ESLint `10`, Prettier `3.9.10`, Node `>=22.12.0`. User FE adds `@stomp/stompjs` `7.5.0` & `sockjs-client` `1.6.1`.
- **Production Build Security Guards (`vite.config.js`):**
  - Both Frontends throw at `vite build` if `VITE_API_BASE_URL` is missing or not a strict `https:` origin without path/credentials.
  - Build injects `<meta http-equiv="Content-Security-Policy" content="script-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'">` and `referrer="strict-origin-when-cross-origin"`.
- **CSS & UI Rules:** Semantic CSS classes inside `@layer components` in `src/index.css`; sticky headers keep fixed vertical padding with scroll hysteresis (`MainLayout.jsx`); UI text through `i18next`; Prettier formats `.js`, `.jsx`, `.css`, `.json`, and `.md` files (`npm run format:check`).

---

## 3. Module Inventory Across All 3 Repos (`2026-12-08`)

### 3.1 Backend (`c:\Do An Tot Nghiep`) — 31 Top-Level Packages + `shared/` + `notification-lambda/`
- **Core Auth, RBAC & Audit:** `user`, `role`, `permission`, `userrole`, `security`, `adminaudit` (`AdminAuditController` `/api/v1/admin/audit`).
- **Store, Catalog & Product:** `store`, `category`, `catalog` (`CatalogController` `/api/v1/catalog/variants/**`), `product` (includes `ProductController` & `ProductReportController`), `pricing` (`ReferencePriceController` `/api/admin/reference-prices/**` supporting Appraisal reference lookup; `pricing.auto` deprecated — Auto-Pricing cancelled, pending code cleanup), `wishlist`, `review`.
- **Negotiation & Messaging:** `offer`, `chat`, `notification` (PostgreSQL `notifications` inbox + `notification_outbox` → SQS).
- **Commerce & Finance:** `cart`, `order` (`CheckoutGroupController`, `OrderController`, `StoreOrderController`, `AdminOrderController`, `OrderFunds`, `OrderCompletionScheduler`, `OrderFundsScheduler`), `payment`, `voucher` (`voucher_redemptions`), `commission`, `wallet`, `refund` (entity stub only).
- **Trust & Operations:** `appraisal` (6 modules), `appraiser` (`AppraiserController`, `AdminAppraiserController`), `dispute`, `analytics` (Admin, Seller, Buyer).
- **Shared / Infra:** `common` (`exception`, `response`, `ratelimit` Redis/Memory Bucket4j, `storage` S3/PDFBox/ImageIO + `S3FileCleanupJob`), `config`, `controller`, `infrastructure`.

Total: **45 controllers** (44 `*Controller.java` + package-private `AdminAuditController`), **48 `@Entity` classes** (+ 4 SQL/JDBC tables: `notification_outbox`, `catalog_variants`, `catalog_price_observations`, `voucher_redemptions`), **7 `@Scheduled` jobs**, **71 test Java files**.

### 3.2 User Frontend (`src/features/`) — 21 Modules (`97` test files / `619` tests)
`analytics`, `appraiser`, `auth`, `cart`, `chat`, `checkout`, `disputes`, `marketplace`, `notifications`, `offers`, `orders`, `payments`, `pricing` *(legacy Auto-Pricing folder pending cleanup)*, `products`, `profile`, `reviews`, `stores`, `system`, `vouchers`, `wallet`, `wishlist`.
Layouts: `MainLayout`, `AuthLayout`, `StoreDashboardLayout`, `AppraiserLayout`.
Guards: `GuestOnly`, `RequireAuth`, `RequireRole`, `RequireAdminRole`.

### 3.3 Admin Frontend (`src/features/`) — 15 Modules (`30` test files / `130` tests)
`analytics`, `appraisers`, `auth`, `categories`, `dashboard`, `disputes`, `moderation` (`ProductReportsPage`, `AdminAuditPage`), `orders`, `products`, `profile`, `referencePrices`, `stores`, `users`, `vouchers`, `withdrawals`.
Layouts & Guards: `AuthLayout`, `AdminLayout`, `ProtectedRoute`, `RequirePermission` (`USER_STORE_MANAGE`, `DISPUTE_ADJUDICATE`, `ADMIN_PORTAL_ACCESS`, `VOUCHER_SYSTEM_MANAGE`).

---

## 4. Key Verified Contracts & Architecture Invariants

1. **Auth, Dual Cookies & CSRF:**
   - Access token (`15m`, `JwtService`) lives in JS memory or token storage namespace (`moldy-market:user:access-token` / `moldy-market:admin:access-token` — note `tokenStorage.js` implementation on hardened branch).
   - Refresh cookie isolation (`AuthController`): User FE sends `X-Moldy-Auth: 1` → cookie `moldy_refresh`; Admin FE sends `X-Moldy-Auth: admin` → cookie `moldy_admin_refresh` (`HttpOnly`, `Secure`, `SameSite=${security.cookie.same-site:Lax}`, `Path=/api/v1/auth`). Refresh rotates token & revokes all user sessions on reuse.
   - Timed user locks: `PATCH /api/v1/admin/users/{id}/lock` accepts optional `durationMinutes`; `UserLockExpirationScheduler` runs every 60s; locking a store owner sets `Store.blockedByOwnerLock = true` and blocks the store (`StoreService.blockStoreByOwnerLock`).

2. **Checkout, Payment, `OrderFunds` & Disputes:**
   - Secondhand items are single-unit (`quantity = 1`).
   - Online checkout reserves products for **15 minutes** (`CheckoutExpirationScheduler` expires every 60s) and reserves voucher redemptions (`voucher_redemptions` enforces max 1 use per `(voucher_id, user_id)`).
   - Accepted Offers (`GET /api/v1/offers/product/{productId}/active`) apply offer pricing within a **24h** checkout window and reject vouchers with `400 OFF_010` (`OFFER_VOUCHER_NOT_ALLOWED`).
   - `SePayWebhookVerifier` validates either `X-SePay-Signature` + `X-SePay-Timestamp` (HMAC-SHA256, ±300s) or `Authorization: Apikey <key>` (`sePay.webhook.api-key`).
   - Payment / COD collection records `OrderFunds` (`HELD`). Once `Order` is `DELIVERED` and paid for **72 hours**, `OrderCompletionScheduler` transitions it to `COMPLETED` (setting `returnDeadline = completedAt + 7 days`). Once `returnDeadline` passes without dispute, `OrderFundsScheduler` captures `OrderFunds` (`HELD → CAPTURED`) and credits `Wallet.availableBalance`.
   - Buyer disputes (`DisputeController`) move `COMPLETED` → `DISPUTED` before `returnDeadline`; Admin `APPROVE` refunds buyer wallet via `OrderFundsService.refundDisputedOrder` (`REFUNDED`); `REJECT` closes dispute so settlement proceeds.

3. **Offer ↔ Chat Mirroring & Appraisal Conversation:**
   - `OfferChatEventListener` (`AFTER_COMMIT`) mirrors offer events into buyer ↔ store-owner chat via `Message` (`type = TEXT`, `offerId != null`, `attachedProductId != null`) pushed over `/user/queue/messages`.
   - `ChatAccessPolicy` blocks internal staff ↔ store-owner customer chat (`CHAT_STORE_MEMBER`) and closed/inactive users.
   - `AppraisalConversationService` creates/reuses real chat conversations via `ConversationService`. Admin approval in `AdminAppraiserController` grants role `APPRAISER`, and `RoleInitializer` backfills missing `APPRAISER` roles on startup. Shop rejections reach 3 → 24h `appraisal_cooldown_until` (`APPRAISAL_SHOP_COOLDOWN`).

4. **Notifications & Outbox:**
   - In-app notifications are written synchronously `BEFORE_COMMIT` into PostgreSQL `notifications` (`NotificationService.create`) and queried via opaque cursor pagination (`GET /api/v1/notifications`).
   - When `notifications.outbox.enabled=true` (`prod` env), `OutboxService` inserts JSONB payloads into `notification_outbox`, `OutboxPublisher` claims batches with `FOR UPDATE SKIP LOCKED` and sends to AWS SQS, and `notification-lambda` delivers emails via **Brevo** (`BrevoEmailService`).

5. **Known Quirks:**
   - `GET /api/v1/orders/me` still throws `404 ORDER_003` when empty; User FE catches `404` and returns `[]`.
   - List endpoints for wallets/transactions, payments, withdrawals, disputes, and vouchers return JSON arrays rather than `PagedResponse`.
   - No Flyway/Liquibase runner in `pom.xml`; apply reviewed scripts in `deploy/sql/` manually before running `prod` (`ddl-auto: validate`).

---

## 5. Fast Verification Commands

### Backend (`c:\Do An Tot Nghiep`)
```powershell
# Compile main + test sources
.\mvnw.cmd test-compile

# Windows sandbox Mockito self-attach workaround when running Mockito unit tests:
$env:JDK_JAVA_OPTIONS='-javaagent:"C:\Users\T-A COMPUTER\.m2\repository\net\bytebuddy\byte-buddy-agent\1.18.10\byte-buddy-agent-1.18.10.jar"'
.\mvnw.cmd test -DforkCount=0 "-Dtest=NotificationEventFactoryOfferTest"

# Full verification (requires Docker / Postgres)
.\mvnw.cmd clean verify
```

### User Frontend (`c:\Do An Tot Nghiep - frontend\Moldy-Market-User-Frontend`)
```powershell
npm run format:check
npm run lint
npm test
# Production build requires HTTPS VITE_API_BASE_URL:
$env:VITE_API_BASE_URL='https://api.example.com'; npm run build
```

### Admin Frontend (`c:\Do An Tot Nghiep - frontend\Moldy-Market-Admin-Frontend`)
```powershell
npm run format:check
npm run lint
npm test
$env:VITE_API_BASE_URL='https://api.example.com'; npm run build
```
