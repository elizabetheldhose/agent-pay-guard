# Limely backend

Spring Boot 3.4 service containing the existing investigator endpoints, the catalog and cart APIs, and phone sign-in. Catalog persistence uses PostgreSQL 16, Flyway migrations, and DTO-only responses. Investigator behavior and route paths are unchanged.

## Local PostgreSQL and dev seed

The Maven compiler is configured for Java 25; use a JDK 25 installation to run the commands below.

1. From the repository root, copy `.env.example` to `.env` and set local-only values for `POSTGRES_PASSWORD`, `REDIS_PASSWORD` and `LIMELY_OTP_SECRET` (32+ characters, e.g. `openssl rand -base64 48`).
2. Start PostgreSQL and Redis: `docker compose up -d`.
3. Run the backend with the dev profile. Either:
   - **Windows / PowerShell:** from the repository root, run `.\run-backend.ps1`. It loads the root `.env` into the current PowerShell session and runs `mvn spring-boot:run` with the dev profile from `backend/`. Pass Spring arguments after it, e.g. `.\run-backend.ps1 --server.port=8089`.
   - **Any shell:** from `backend/`, run `mvn spring-boot:run -Dspring-boot.run.profiles=dev`.

   About `run-backend.ps1`:
   - **Which variables it sets:** every `KEY=VALUE` line in `.env`. Optional quotes and an `export ` prefix are allowed, and comment lines are skipped. A `.env` value replaces a session variable of the same name, and the variables stay set in that PowerShell window after the backend stops.
   - **What it prints:** only the variable names, never the values.
   - **Checks before starting:** it stops early if `.env`, `POSTGRES_PASSWORD`, `REDIS_PASSWORD` or a 32+ character `LIMELY_OTP_SECRET` is missing, or if `mvn` isn't on `PATH`.
   - **Execution policy:** if your policy blocks scripts, run it with `powershell -ExecutionPolicy Bypass -File .\run-backend.ps1`.

   The sign-in code is printed to this console (`[DEV ONLY] Sign-in code for … is 123456`).

The dev profile imports `../.env`, runs Flyway, validates the schema with Hibernate, and seeds categories, sellers, and products from `src/main/resources/seed/` only if all three catalog tables are empty. The database data persists in the named `limely-postgres-data` volume. Override datasource configuration with `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` when needed.

## Catalog endpoints

- `GET /api/categories`
- `GET /api/products?category=fruits&sort=popular&page=0&size=20` (`sort`: `popular`, `price_asc`, `price_desc`; `size` 1–50)
- `GET /api/products/{slug}`

### Search (`q`)

`GET /api/products?q=tomoto&category=vegetables&page=0&size=6` searches product name and category name (never descriptions, which are seller-written text). It combines with `category` and paging.

- `q` is trimmed and must be 2 to 64 characters, with no control characters; otherwise 400. Leave `q` out for the normal listing.
- A product matches when its name or category name starts with the text, has a word that does, or is close by trigram `word_similarity` (PostgreSQL `pg_trgm`, threshold 0.35, so "tomoto" finds "Tomato"). `%`, `_` and `\` are matched as plain text.
- Order: name-prefix matches first, then similarity, then popularity (rating count, rating), then id. **`sort` is ignored when `q` is present** (an invalid `sort` is still a 400).
- Out-of-stock products are returned (stock 0); inactive ones are not.
- The threshold is applied with `set_config(..., true)`, which lasts one transaction, so the setting and both queries run inside one `@Transactional(readOnly = true)` method (`ProductSearchRepository.search`). Migration `V9__product_search_trigram.sql` creates the extension (trusted since PostgreSQL 13) and the GIN indexes.
- Migration numbering: search took V9, so Stage 1b's `assistant_llm_call.timed_out` migration is now **V11** (product images took V10).

Only active products are returned. Money values are integer paise. Invalid query values return RFC 7807 400 responses; missing or inactive product slugs return RFC 7807 404 responses.

## Guest cart endpoints

- `GET /api/cart`: never creates a session; without a valid `limely_sid` cookie it returns an empty cart.
- `POST /api/cart/items` `{"productSlug":"tomato","quantity":1}`: atomic increment, capped at `min(stock, limely.cart.max-quantity-per-line)`. The first successful write creates the session and sets the cookie.
- `PATCH /api/cart/items/{slug}` `{"quantity":3,"expectedVersion":7}`: sets the quantity (`0` removes the line).
- `DELETE /api/cart/items/{slug}?expectedVersion=7`

Responses contain `lines`, `bill`, `itemCount` and `version`. Errors are RFC 7807: 400 validation, 404 unknown or inactive product (or a line not in the cart), 409 stale `expectedVersion` (with `currentVersion`), 422 out of stock.

- **Session token:** a random 256-bit value. Only its SHA-256 hash is stored, in `shopper_session`.
- **Cookie:** `HttpOnly; SameSite=Lax; Path=/`, valid 30 days. It is `Secure` everywhere except the `dev` profile (`limely.session.cookie-secure`).
- **Fees:** set in `application.properties` under `limely.cart.*`.
- **Concurrency:** every write takes row locks in the order session → cart → cart_item, which rules out deadlocks.

## Phone sign-in (OTP)

- `POST /api/auth/otp/request` `{"phone":"+919845122107"}` → `202 {"retryAfterSeconds":30}`. Identical for registered and unknown numbers.
- `POST /api/auth/otp/verify` `{"phone":"+919845122107","code":"482913"}` → `200 {"user":{…},"isNewUser":true,"cartMerge":{"merged":false,"linesAdded":0,"linesCapped":0}}` and a new `limely_sid` cookie.
- `POST /api/auth/logout` → `204`, deletes this device's session and clears the cookie.
- `GET /api/me` → `200` user (phone masked as `+91•••••22107`) or `401`. `PATCH /api/me` `{"name","email"}`, `POST /api/me/addresses` `{"label":"HOME|WORK|OTHER","line1","city","pincode"}` → `201`.

Rules, all enforced server-side:

- **Phone format:** Indian mobile numbers only, as `+91` followed by 10 digits starting 6–9.
- **Code generation and storage:** a 6-digit code from `SecureRandom`. Redis stores only `HMAC-SHA256(LIMELY_OTP_SECRET, phone + ":" + code)` for 5 minutes. Comparison is constant-time and the code is deleted on success.
- **Redis key names:** built from `HMAC(secret, phone)` and `HMAC(secret, "ip:" + ip)`, so a Redis dump can't be matched against phone numbers.
- **Wrong codes:** 5 wrong codes delete the code and lock the phone for 15 minutes.
- **Send limits:** a 30-second resend cooldown, 5 sends per phone per hour, and 20 requests per client IP per hour (`limely.auth.ip-hourly-limit`; the `dev` profile sets 200, see [Known limitations](#known-limitations)). Every refusal is a `429` problem with a `code` (`otp_locked`, `otp_cooldown` or `otp_rate_limited`), `retryAfterSeconds` and a `Retry-After` header.
- **Client IP:** the IP is the TCP peer address. Forwarded headers are ignored, because the Next.js rewrite proxy passes a client's `X-Forwarded-For` through untouched. Behind that proxy every browser therefore shares one per-IP bucket (see [Known limitations](#known-limitations)).
- **Logging:** phones are masked in logs and codes are never logged, except by the dev-only `ConsoleOtpSender`, which prints the code.
- **Fail closed:** there is no `OtpSender` outside the `dev` profile, so the application **does not start** until a real sender bean is added. A missing secret also stops startup. If Redis is unavailable, the OTP endpoints return `503`, and the error log names the exception class and message, with the Redis password, OTP secret and hex key names masked.
- **On success, in one transaction:**
  1. Find or create the user.
  2. Merge the guest cart into the user's cart. With no user cart, the guest cart is reassigned. Otherwise the result is the union of both: the larger quantity wins, the user's `price_at_add` is kept, quantities are capped at `min(stock, 10)`, and inactive lines are kept but not billed.
  3. Rotate the session: issue a new token and delete the old session row. Sessions on other devices stay valid.
- **Cart ownership:** one user cart is shared by all of that user's devices.

**Origin check (CSRF).** `POST`, `PATCH`, `PUT` and `DELETE` under `/api/**` need an `Origin` header from `limely.security.allowed-origins`, which defaults to the CORS origins. Requests without one get `403`. The investigator's `/api/v1/**` is exempt. So are exactly `POST /api/trust/attempts` and `POST /api/trust/cart-snapshots`. Agents call those two, and they authenticate only by an Ed25519 signature: the handlers never read the session cookie.

## InstantTrust: agent payment authorization

InstantTrust lets an AI shopping agent pay **only** within limits the user approved. An approved attempt reserves its amount against the week's budget and is then paid exactly once by the payment executor (see [Payment execution](#payment-execution)). All money is integer paise, and every decision is made on the server.

**Pieces** (package `trust`, migration `V4__trust_core.sql`):

- **Agent keys.** The user pastes an agent's Ed25519 public key on the Limits page (base64 X.509 SPKI, 44 bytes). The server never sees a private key.
- **Mandates.** Weekly budget, per-order limit, ask-above amount, allowed categories, trusted sellers, and validity (7 or 30 days).
  - The server writes the consent text, and the UI shows it verbatim.
  - The create call must send back the text's SHA-256, or the server returns 409 `consent_changed`.
  - An agent has at most one live mandate at a time.
- **Weekly periods.** These are calendar weeks, Monday 00:00 to Sunday 23:59 in Asia/Kolkata. Timestamps are stored in UTC. `mandate_period.spent_paise` is the amount reserved by approved attempts.
- **Cart snapshots.** These freeze the agent owner's cart at current prices, plus the server-computed bill. Snapshots are immutable (a trigger enforces it) and hashed in the format documented in `SnapshotCanonical`.
- **The gate** (`AuthorizationGate`). Checks run in this order, and the first failure decides:
  1. `SIGNATURE`: an ACTIVE key of the mandate's agent signed the request. On failure the gate returns 401 and stores nothing.
  2. Idempotency: the same key with the same payload returns the stored decision. The same key with a different payload returns 409.
  3. `STALE_TIMESTAMP` (more than 2 minutes off), then `NONCE_REUSED`.
  4. `MANDATE`, `SNAPSHOT`, `CATEGORY`, `PRICE_MISMATCH` (amount, prices or fees changed), `PRODUCT_UNAVAILABLE`, `PER_ORDER_LIMIT`, then `WEEKLY_LIMIT`, checked under the lock on the week's period row.
  5. `SELLER_UNVERIFIED`, `NEW_SELLER` or `ASK_ABOVE`: the attempt becomes `NEEDS_USER` and nothing is reserved.
     - `SELLER_UNVERIFIED`: a seller in the snapshot is not verified on the platform. The gate reads `seller.verified` from the database at decision time, through the snapshot's seller ids. It never uses caller data and never stores it in the snapshot. It applies even to an allowlisted seller and even when `newSellerRequiresApproval` is false.
     - `NEW_SELLER`: a seller is not in this mandate's allowlist (and `newSellerRequiresApproval` is true).
     - If both seller reasons apply, the ledger's `checks` array records both as `NEEDS_USER`, and `failed_check` is `SELLER_UNVERIFIED`.

  If every check passes, the attempt is `APPROVED` and the amount is reserved in the same transaction.
  - When the user approves a `NEEDS_USER` attempt, the server re-runs step 4 under the same locks. That re-checks that the mandate is still ACTIVE and unexpired and the agent key is still ACTIVE, and that price, availability and limits still hold. The weekly limit is judged against, and the amount reserved in, the IST week of the approval.
  - Signature, timestamp and nonce are not re-run: they authenticate the agent's request, which was verified when the attempt was stored. The user's session authenticates the approval.
  - The approval answers the seller checks for that one attempt only. Trust in the seller is never stored.
  - If a re-check fails, nothing is reserved, the attempt becomes `REJECTED`, and the ledger gets `ATTEMPT_APPROVAL_REFUSED` (not `ATTEMPT_USER_APPROVED`).
- **Unverified sellers in a mandate.** They can be chosen, but the consent text (and so its hash) carries a warning line saying the user will still be asked before paying them.
- **Ledger.** One SHA-256 hash chain per user. The hash input format is documented in `LedgerService`, and it includes `userId` and `seq`. Triggers reject `UPDATE`, `DELETE` and `TRUNCATE` on `ledger_entry`. `GET /api/trust/ledger/verify` recomputes the chain and compares the tip with `ledger_head`, which also catches entries removed from the end.

- **Revoking an agent** (`POST /api/trust/agents/{id}/revoke`): the key is marked `REVOKED` and every ACTIVE mandate of that agent is revoked in the same transaction. The ledger gets `AGENT_REVOKED`, plus a `MANDATE_REVOKED` for each of those mandates.
  - The agent's next requests fail `SIGNATURE`.
  - Approving a payment of that agent that is still waiting for you fails `MANDATE`.
  - Check 4 also refuses any mandate whose agent isn't ACTIVE.
- **Waiting payments expire after 24 hours.** An overdue `NEEDS_USER` attempt shows as expired, and approve/decline answer 409 `attempt_expired`. This is decided by its age at request time, so it holds even before the job runs.
  - The housekeeping job then stores the state `EXPIRED` and appends `ATTEMPT_EXPIRED` to the ledger.
  - Expired requests stay listed for 7 days.
- **Housekeeping** (`TrustHousekeeping`, every `limely.trust.housekeeping.interval`, default 1 minute) does two things:
  - It expires overdue attempts.
  - It deletes `used_nonce` rows older than `limely.trust.nonce-retention` (default 10 minutes). That's safe because a replay of a nonce first used at time S passes the 2-minute timestamp check only until S + 4 minutes. Startup fails if the retention is set below 4 minutes.
  - Tests set `limely.trust.housekeeping.enabled=false` and call the job directly.

**Lock order** (documented in `MandateRepository`): `agent_key` → `mandate` (FOR SHARE in the gate, row lock on revoke) → `payment_attempt` + `payment_outbox` (locked together, one statement) → `cart_snapshot` → `mandate_period` → `ledger_head`. No trust path locks `app_user` or a cart.

**Endpoints.** These use the session cookie and the Origin check:

- `POST|GET /api/trust/agents`
- `POST /api/trust/agents/{id}/revoke`
- `GET /api/trust/sellers`
- `POST /api/trust/mandates/preview`
- `POST|GET /api/trust/mandates`
- `POST /api/trust/mandates/{id}/revoke`
- `GET /api/trust/attempts?state=NEEDS_USER`
- `POST /api/trust/attempts/{id}/approve|decline`
- `GET /api/trust/payments?limit=20`: recent approved attempts and what happened to the money
- `GET /api/trust/ledger`
- `GET /api/trust/ledger/verify`

The agent endpoints are `POST /api/trust/cart-snapshots` and `POST /api/trust/attempts`, with the headers `X-Agent-Id`, `X-Signature` and `Idempotency-Key`, and `GET /api/trust/agent/attempts/{id}` (headers `X-Agent-Id`, `X-Signature`, `X-Timestamp`; the agent signs `limely-attempt-status-v1\nattemptId=<uuid>\ntimestamp=<unix seconds>`; it shows the gate decision and the payment's progress). For manual testing, use the dev agent in `tools/dev-agent/` (see its README).

**Cart snapshot requests (v1 and v2).** `POST /api/trust/cart-snapshots` takes a signed body and freezes the agent owner's cart at current prices.

- **v1 (unchanged): the whole cart.** Body `{"nonce","timestamp"}`; the agent signs `limely-snapshot-request-v1
nonce=<nonce>
timestamp=<unix seconds>`.
- **v2 (optional): only the named quantities.** Body `{"nonce","timestamp","lines":[{"slug","quantity"}]}`; the agent signs
  ```
  limely-snapshot-request-v2
  nonce=<nonce>
  timestamp=<unix seconds>
  line=<slug>|<quantity>        (one per line, sorted by slug, each preceded by a newline)
  ```
  The snapshot then holds exactly those lines (priced, availability-checked and limit-checked like any snapshot), and the rest of the cart is not part of the payment. A paid snapshot takes only its own quantities out of the cart (`PaymentCartClearer`).
  - It can only narrow a payment. Each line must be in the cart in at least the requested quantity (otherwise `422 snapshot_lines_not_in_cart`); `lines` must hold 1 to 100 entries, each slug once, quantity at least 1, and no `|` or line break in a slug (otherwise `400`).
  - The lines are covered by the signature in both directions: a v1 signature does not verify a body that has `lines`, and a v2 signature does not verify a body without them or with different ones (`401`).
  - The managed Limely Assistant uses v2 so that a task pays only for what it added.

## Payment execution

An `APPROVED` attempt is charged **exactly once** against a payment processor, through an outbox (package `trust.payment`, migration `V6__payment_execution.sql`). There is no LLM and no order fulfilment here, only money moving safely.

**Two separate states.** `payment_attempt.state` stays the gate's decision (`APPROVED` forever), so the one-payment-per-snapshot index, check 5 and the idempotent replay answer are unchanged. What happens to the money lives in `execution_state`:

```
PENDING -> EXECUTING -> SUCCEEDED | FAILED | UNKNOWN
UNKNOWN -> SUCCEEDED | FAILED (status query) | MANUAL_REVIEW (after max-tries)
PENDING -> CANCELLED (the mandate or agent was revoked before the charge started)
```

**Outbox.** In the same transaction that makes an attempt `APPROVED` (the gate, and the user approving a `NEEDS_USER` attempt), the attempt gets `execution_state = PENDING` and `reserved_period_start` (the IST week whose budget was reserved), and a `payment_outbox` row is written with a `processor_key` (UUID). The key is generated once and never changes (a trigger enforces it). A deferred trigger refuses to commit an `APPROVED` attempt without these.

**Executor** (`PaymentExecutor`, scheduled every 500 ms; tests call `pollOnce()`):

1. **Claim**, one payment per short transaction: `SELECT ... FOR UPDATE SKIP LOCKED`, set a lease and a fresh `lease_token`, mark it `EXECUTING`, ledger `PAYMENT_EXECUTING`, **commit**. Two executors can never claim the same row.
2. **Call the processor over HTTP** with the `processor_key` and a 5 s client timeout, with no database transaction open.
3. **Save the result** in a new transaction, only if the caller still holds the `lease_token`:
   - success: `SUCCEEDED`;
   - an explicit decline: `FAILED`, and the reserved amount is released **into `reserved_period_start`**, the week it was reserved in, even if the calendar has moved on;
   - timeout, 5xx or connection error: `UNKNOWN` (never `FAILED`), the reservation is kept, and a status query is scheduled with exponential backoff.

**Recovery.** A row that is still leased after the lease expired (the executor died, e.g. after a successful charge and before saving) is treated exactly like `UNKNOWN`: the executor asks the processor about the key. `SUCCEEDED` becomes `SUCCEEDED`, `DECLINED` becomes `FAILED` plus release, and `NOT_FOUND` means the charge never happened, so it is re-sent with the **same** key (the processor can never charge one key twice). After `max-tries` unresolved rounds the payment goes to `MANUAL_REVIEW` and **keeps its reservation**: money is never released on a guess.

**Circuit breaker.** After 5 consecutive timeouts/5xx, new charges pause for 30 s (status queries continue; a re-send after `NOT_FOUND` waits for the breaker without counting a try). It is in memory, per instance.

**Revoking cancels what has not started.** Revoking a mandate or an agent cancels its `PENDING` payments in the same transaction: `CANCELLED`, the reservation returned to `reserved_period_start`, outbox `DONE`, ledger `PAYMENT_CANCELLED`. `EXECUTING` and `UNKNOWN` payments are never cancelled, because a charge may already exist at the processor.

**A paid order leaves the cart.** When a payment becomes `SUCCEEDED` (the processor's answer, a status query after `UNKNOWN`, or the dev-only manual resolve), the same transaction reduces each cart line by the quantity in that payment's snapshot, never below zero, and deletes a line that reaches zero. Lines or quantities added after the snapshot stay, and the cart version is bumped so a stale client cannot overwrite the result. `FAILED`, declined and `CANCELLED` payments never touch the cart, so the user can retry. The ledger entry `PAYMENT_CART_CLEARED` lists, per snapshot line, `paidQty`, `cartQtyBefore`, `removedQty` and `cartQtyAfter` (it is written even when nothing was removed). Nothing is checked against order history: buying the same product again in a later order is normal.

**One unresolved payment per user.** A user can have only one payment whose money is not settled: an `APPROVED` attempt whose execution state is `PENDING`, `EXECUTING`, `UNKNOWN` or `MANUAL_REVIEW` (`SUCCEEDED`, `FAILED` and `CANCELLED` are final; a `NEEDS_USER` attempt is not a payment yet). It holds across mandates and agents. While one exists:
- a new attempt at the gate is stored as `REJECTED` with `failedCheck` `PAYMENT_IN_PROGRESS` and the reason "Your previous payment is still being confirmed." (HTTP 200, like every other decision; the check runs right after the nonce check);
- approving a `NEEDS_USER` attempt answers 409 `payment_in_progress` and the attempt stays `NEEDS_USER`;
- the assistant does not start a task (409 `payment_in_progress`).

The partial unique index `uq_payment_attempt_user_unresolved` (V12) is the guarantee when two requests race past the check: the loser's transaction rolls back, the gate runs it again, and the check now stores the clean rejection. V12 first looks for users that already have more than one unresolved payment and, if it finds any, stops with a message naming them and changes nothing. A payment's state is a money decision, so settle those payments first (`MANUAL_REVIEW` ones with the dev-only resolve path below), then migrate again. A `MANUAL_REVIEW` payment blocks its user until someone settles it.

**Ledger entries:** `PAYMENT_EXECUTING`, `PAYMENT_SUCCEEDED`, `PAYMENT_FAILED`, `PAYMENT_UNKNOWN`, `PAYMENT_RECONCILED` (a payment that was `UNKNOWN` reached its answer; the payload says the result and whether it was found by `QUERY` or a `RESEND`), `PAYMENT_MANUAL_REVIEW`, `PAYMENT_MANUAL_RESOLVED` (a person settled a `MANUAL_REVIEW` payment; followed by the usual `PAYMENT_SUCCEEDED` or `PAYMENT_FAILED` with `via: MANUAL`), `PAYMENT_CANCELLED`, `PAYMENT_CART_CLEARED` (which cart lines a `SUCCEEDED` payment took out of the cart; always written after `PAYMENT_SUCCEEDED` / `PAYMENT_RECONCILED`).

**Configuration** (`limely.payments.*`, all in `application.properties`):

| Property | Default | |
| --- | --- | --- |
| `processor.base-url` | none, **required** | `LIMELY_PAYMENTS_PROCESSOR_BASE_URL`. The application refuses to start without it, in every profile. |
| `processor.connect-timeout` / `read-timeout` | 2s / 5s | |
| `executor.enabled` | true | tests switch it off and call `pollOnce()` |
| `executor.lease-duration` | 30s | how long a claimed payment belongs to its executor |
| `executor.max-tries` | 8 | unresolved rounds before `MANUAL_REVIEW` |
| `executor.backoff-base` / `backoff-cap` | 1s / 60s | delay doubles every unresolved round |
| `executor.breaker-threshold` / `breaker-open-for` | 5 / 30s | |
| `manual-resolve.enabled` | **false** | dev-only resolve path, see below. Only the `dev` profile turns it on. |

**Settling a `MANUAL_REVIEW` payment (dev only).** With `limely.payments.manual-resolve.enabled=true` (the `dev` profile; **off by default and in every other profile, where the route does not exist**), the signed-in user can call `POST /api/trust/payments/{attemptId}/resolve` with `{"result":"SUCCEEDED"|"FAILED","note":"..."}` on their own `MANUAL_REVIEW` payment. It runs through `PaymentResultService`: `FAILED` returns the reservation to the week it was reserved in, `SUCCEEDED` keeps it, and the ledger gets `PAYMENT_MANUAL_RESOLVED` plus the usual `PAYMENT_SUCCEEDED`/`PAYMENT_FAILED`. Any other state answers 409; another user's payment answers 404. The frontend does not call it. **Self-resolving to `SUCCEEDED` is a claim that the money moved. It is dev-only; a real system would need an operator role** that checks the processor first.

**The fake processor** (package `fakeprocessor`) exists **only under the `dev` and `test` profiles**: under any other profile it has no beans and no endpoints, and the application still needs a real `processor.base-url` to start. The dev profile points the URL at the built-in fake. The executor reaches it only over HTTP, never by a Java call; its tables are in their own schema `fake_processor` (own Flyway history).

- `POST /fake-processor/charges {key, amountPaise, currency}` and `GET /fake-processor/charges/{key}`. The key is unique: a repeated key returns the stored result and never charges twice.
- `POST /fake-processor/faults {mode, sticky}`, `DELETE ...`, `GET ...`. Modes: `DECLINE`, `TIMEOUT_NO_CHARGE`, `CHARGE_THEN_TIMEOUT` (charge, then stall past the client timeout), `ERROR_500_AFTER_CHARGE`, `ERROR_500_NO_CHARGE`, `SLOW`. One-shot unless `sticky`.  **Fault modes are for local use only.** They need the explicit opt-in `limely.fake-processor.faults.enabled=true` (default `false`; `application-dev.properties` and the test setup turn it on) **and** no hosted profile (`demo`, `prod`, `production`) among the active profiles; a hosted profile always wins over the opt-in. Otherwise the three fault endpoints answer 404 and a fault already stored in the database is ignored, so **hosted payments always succeed**. When you deploy the public demo, activate the `demo` profile (for example `SPRING_PROFILES_ACTIVE=dev,demo`) or leave `limely.fake-processor.faults.enabled` unset. See `FaultGuard`, `FaultGuardTest` and `HostedPaymentsAlwaysSucceedTest`.
- A test-only crash hook (`PaymentCrashHook`) throws after a successful charge and before the result is saved, to simulate the executor dying at the worst moment.

**Paying for your own cart (human checkout, migration `V14__human_payments.sql`).** A signed-in user pays for their WHOLE cart. Their session identifies them and paying is their own consent, so there is no mandate, no weekly budget and no agent signature. Everything after that is the pipeline above: `cart_snapshot` (agent null) → `payment_attempt` stored directly as `APPROVED` → outbox → exactly-once executor → processor → ledger → `PaymentCartClearer` on `SUCCEEDED`.

- `payment_attempt.payer` is `AGENT` or `USER`. A `USER` row has no `agent_id`, `mandate_id` or `reserved_period_start` (a CHECK enforces the shape; existing rows are `AGENT`), and reserves nothing, so a failed payment releases nothing and keeps the cart.
- One unresolved payment per user (V12) covers both payers: while an agent payment is `UNKNOWN`/`MANUAL_REVIEW`, checkout answers 409 `payment_in_progress` ("Your previous payment is still being confirmed."), and the gate and the assistant refuse while a human payment is unresolved. Checkout also answers 409 `assistant_task_active` ("Limely Assistant is working on your cart.") while an assistant task is `RUNNING`, `AWAITING_USER` or `PAYING`.
- Idempotency: one `Idempotency-Key` per checkout attempt. The same key returns the payment it created and never makes a second one (a double click, a refresh or a retry). The key is stored as `u:` + a hash of the user id and key, so it cannot collide with another user's key or an agent's. A refused checkout (empty cart 422 `cart_empty`, changed cart 409 `cart_changed`, blockers above) stores nothing.
- Ledger: `CHECKOUT_STARTED` (payer `USER`, no agent or mandate; InstantTrust never "decided" this payment), then the same `PAYMENT_*` and `PAYMENT_CART_CLEARED` entries as an agent payment. Every payment entry now records `payer`.

| Endpoint | |
| --- | --- |
| `GET /api/checkout` | the cart to be paid, and `blocker` (null, or why Pay must not be offered) |
| `POST /api/checkout` | header `Idempotency-Key`, body `{"expectedTotalPaise": n}` (the total the user saw). 202 with the payment |
| `GET /api/checkout/payments/{id}` | the user's own payment, to poll until settled |
| `GET /api/orders?payer=all\|agents\|me&limit=20&before=<cursor>` | paid orders, newest first, with the payer; `nextBefore` is the cursor for the next page |
| `GET /api/orders/{id}` | items, quantities, amounts, fees, time, payer, status and the related ledger entries |

There is no orders table: an order is a `SUCCEEDED` approved payment read through its snapshot, whoever paid. Every query is scoped to the session's user; another user's order is a 404. Human purchases count toward "order again" and the assistant's usual items.

**Deploying.** Set `LIMELY_PAYMENTS_PROCESSOR_BASE_URL` for the real processor. Nothing in this repository talks to a real one yet.

## Limely Assistant (AI shopping assistant runtime)

The assistant is an agent like any other: it signs requests with an Ed25519 key and goes through the same
authorization gate over HTTP. What is new is that the server holds the key (a *managed* agent) and runs a
loop that asks a model for tool calls. In this version the model is **scripted** (`ScriptedLlmClient`); a
Bedrock client plugs in later by implementing `LlmClient`, with no other change.

**Turn on** (`POST /api/assistant/enable`): creates an Ed25519 key pair, registers the public key in
`agent_key` (`managed = true`), and stores the private key encrypted (AES-256-GCM, agent id as AAD) in
`agent_private_key`. The user then approves limits for it through the normal mandate flow. The private key
is decrypted only inside `ManagedAgentSigner.sign`, never logged, never returned by an endpoint, and never
placed in a prompt or tool result (`AssistantSecretsTest` scans responses, events, ledger, logs and prompts).

**Configuration**

| Setting | Meaning |
| --- | --- |
| `limely.assistant.enabled` | Off by default; on in the dev profile. |
| `LIMELY_AGENT_KEY_ENCRYPTION_KEY` | **Required when enabled** (startup fails without it): base64 of 32 random bytes, `openssl rand -base64 32`. |
| `limely.assistant.max-tool-calls` | 15 tool calls per task (a failure, `FAILED`). The safety caps below are separate. |
| `limely.assistant.tasks-per-hour` | 10 tasks per user per hour. |
| `limely.assistant.llm.provider` | `scripted` (default, no network), `bedrock` or `ollama` (a local model, see below). The old single key `limely.assistant.llm` fails startup. |
| `limely.assistant.llm.region` / `.model-id` / `.max-output-tokens` | `region`: Bedrock only (blank = `aws.region`; credentials only from the AWS default chain, e.g. `AWS_PROFILE`). `model-id`: required for `bedrock` and `ollama`. `max-output-tokens` defaults to 1024. |
| `limely.assistant.pricing.*` | Model prices in USD per million tokens; `inr-per-usd` is display only. With `bedrock`, both prices must be set explicitly (startup fails otherwise). `pricing.providers.<provider>.*` replaces the two prices for that provider only; `ollama` is 0 (with or without an entry). Every model call is stored in `assistant_llm_call` with its tokens and cost; cost is micro-USD. |
| `limely.assistant.limits.defaults.*` | Per-task safety caps, see **Safety caps** below: `max-calls` 12, `max-total-tokens` 60000, `max-duration` 90 s (active time), `max-payment-requests` 1, `call-timeout` 30 s, `retry-base-delay` 0.5 s, `retry-max-delay` 4 s. |
| `limely.assistant.limits.providers.<name>.*` | Overrides for one provider (by its `llm.provider` name); sets only what differs. |
| `limely.assistant.daily-budget-usd` / `budget-zone` | Daily model budget, $2.00 per calendar day in `Asia/Kolkata`. |
| `limely.assistant.dev-demo` | Enables `POST /api/assistant/tasks/dev-demo` (the scripted demo). Dev only. |

> **Production uses a KMS.** An environment variable holds the key-encryption key only so the feature works
> in development. In production, wrap the key with a KMS (for example AWS KMS envelope encryption: keep a
> data key per agent encrypted by a KMS key, decrypt it in `AgentKeyCipher`), restrict `kms:Decrypt` to this
> service, and rotate the key (`agent_private_key.key_version` is there for that).

**Trust model.** A task has a `TaskScope` (mode, requested items, allowed categories, `maxTotalPaise`)
produced by the INTENT step *before any product data is read*, validated in code (categories must be a
subset of the mandate's; the total at most the lesser of this week's remaining budget and the per-order
limit), stored once, and immutable (a database trigger refuses edits). The tool layer is plain code that
enforces it; the model only asks:

- add/raise a line in a category outside the scope: **rejected** (`REJECTED_BY_SCOPE`, `TOOL_REJECTED` in the ledger);
- in scope but neither requested, a usual item, nor already in the cart: **not added**, recorded as a
  pending addition the user must approve or decline (`SKIPPED` + `PENDING_ADDITION`);
- lines that were in the cart before the task started can never be lowered below their quantity or removed;
- `request_payment()` takes no arguments: code takes a server snapshot, refuses a total above `maxTotalPaise`,
  signs the attempt with the managed key (amount = the snapshot's total) and submits it to `/api/trust/attempts`;
- **a task pays only for what it added.** The snapshot is a v2 snapshot of the quantities the task itself put in the cart
  (its own add/raise tool calls plus additions the user approved, kept in `assistant_task_added`, migration V13), capped
  at what is in the cart. Lines that were already in the cart, and anything the user adds by hand while the task runs,
  are not paid and stay in the cart. Amount, fees and every gate check are computed on that snapshot. A task that
  added nothing sends no payment request. Its summary says what is left: "Your cart still has Curd (not included in this
  payment).";
- catalog text in tool results is wrapped in `<untrusted_catalog_data>` and the system prompt says it is data;
- there is no tool to approve payments, change mandates or keys, change account data, or reach another user.

**Endpoints** (signed-in, Origin-checked): `POST /api/assistant/enable`, `GET /api/assistant/status`,
`POST /api/assistant/tasks`, `GET /api/assistant/tasks/{id}`, `GET /api/assistant/tasks/{id}/events` (SSE, stored
events replay, `Last-Event-ID` resumes), `POST .../cancel`, `POST .../additions/{id}/approve|decline`. A task that
is not the caller's is a plain 404. A gate `NEEDS_USER` decision is answered with the existing
`/api/trust/attempts/{id}/approve|decline`; a reconciler (every second) moves the task on.

### Running with a local model (Ollama)

Free, and slow on a CPU. Every model call still goes through `MeteredLlm`, so the caps, the per-call timeout and
the usage log work exactly as for Bedrock; the log rows have `provider = ollama`, the model name, the tokens
Ollama reports, and `cost_micro_usd = 0` (so local calls never count toward the daily budget).

```bash
ollama pull qwen3:4b-instruct-2507-q4_K_M
```

```properties
limely.assistant.llm.provider=ollama
limely.assistant.llm.model-id=qwen3:4b-instruct-2507-q4_K_M
# optional (these are the defaults, except temperature and seed, which are sent only when set):
limely.assistant.llm.ollama.base-url=http://localhost:11434
limely.assistant.llm.ollama.num-ctx=16384
limely.assistant.llm.ollama.keep-alive=10m
limely.assistant.llm.ollama.context-guard-ratio=0.85
limely.assistant.llm.ollama.truncation-ratio=0.95
#limely.assistant.llm.ollama.temperature=0
#limely.assistant.llm.ollama.seed=42
```

- **Use an instruct model.** The old `qwen3:4b` always thinks and must not be used. `think` is never sent.
- **Limits.** `limits.providers.ollama.call-timeout=PT120S` and `max-duration=PT10M` are set; every other cap keeps
  its default. A timed-out call is logged (`timed_out`, estimated tokens, cost 0) and the request is cancelled so
  Ollama stops generating: it serves one request at a time on a small machine, and a request left running would
  block the next call.
- **No forced tool call.** Ollama cannot force `submit_scope`. If the INTENT reply has no `submit_scope` call, the
  model is asked once more (the model's text plus a short correction), as a normal counted call. If that reply
  has none either, the task fails with "the model did not submit a scope after a second try". A scope is never
  read out of plain text. (`submit_scope` is checked by `TaskScope.validate`, not by `ToolSchemas.validate`, which
  only knows strings and integers; its arrays and numbers are checked strictly, so a number sent as a string
  fails the task.)
- **Context window.** `num-ctx` is sent with every request and must stay constant, because changing it makes Ollama
  reload the model and drop its prompt cache. Two guards turn a silent truncation into a clean failure, both
  ending the task `FAILED` (not `STOPPED_LIMIT`; there is no limit kind for it and no migration):
  1. *Before sending:* if estimated prompt tokens (3 characters per token) + `max-output-tokens` reach
     `num-ctx x context-guard-ratio`, nothing is sent, nothing is counted or logged, and the task stops with
     "This request needs more text than the local model can hold at once".
  2. *After the reply:* if the `prompt_eval_count` Ollama reports reaches `num-ctx x truncation-ratio`, the start of
     the conversation may have been dropped. The call is logged (it was billed in tokens), the reply is discarded
     and none of its tool calls run; the task stops with "The local model may have run out of memory for this
     request".
- **Evaluations: run them one at a time.** Ollama's prompt cache only helps one conversation at a time (a cold
  agent call takes about 30 s, a cached one about 3 s on a CPU), so parallel runs make each other slow and can hit
  the timeout. For repeatable runs set `temperature` and `seed`.

### Safety caps (migration V11)

Every model call goes through `MeteredLlm`, which checks the caps **before** the call. Reaching one ends the task
in its own final state, **`STOPPED_LIMIT`** (not `FAILED`; the frontend shows which limit), and appends
`ASSISTANT_LIMIT_REACHED` to the user's ledger (`taskId`, `limit`, `limitValue`, `observed`, `unit`), followed
by the usual `TASK_FINISHED` (state `STOPPED_LIMIT`). The caps apply to user tasks and evaluation runs alike.

| Limit | Meaning (default 12 / 60000 / 90 s / 1) | Checked |
| --- | --- | --- |
| `CALLS` | Model calls per task. The intent step is call 1. A throttled call that is retried is **one** call. | Before each model call. |
| `TOKENS` | Input plus output tokens per task. The task stops before the next call once usage is at or above the cap, so one call may overshoot. | Before each model call. |
| `TIME` | **Active running time** per task: time in `RUNNING` only. Time waiting for the user (`AWAITING_USER`) or for a payment (`PAYING`) does not count. Retry backoff does. | Before each model call (and before each retry). |
| `PAYMENTS` | Payment requests the **model** makes per task. Counted when the model asks, whatever comes of it (blocked by scope, rejected by the gate, waiting for pending additions), so a rejected request cannot simply be asked again. Sending the payment again in code after the user decided pending additions, and the user approving a request waiting in `NEEDS_USER`, are not counted. | Before `request_payment`. |
| `DAILY_BUDGET` | Sum of `cost_micro_usd` of `source = 'APP'` model calls on the current calendar day in `Asia/Kolkata`; `EVAL` calls are excluded. The `Clock` bean decides what day it is. | Before each APP model call (the intent call included). |

- **A stop never touches a payment request already waiting for the user** (`NEEDS_USER`): it stays approvable for
  its 24 hours, exactly as before. (A cancel still declines it; a stop does not.) Pending additions are cancelled,
  as for every final state, because a finished task cannot resolve them.
- **Active time** is two columns on `assistant_task`: `active_ms` (closed `RUNNING` segments) and `running_since`
  (the open one, NULL when not running). `AssistantRepository.transition` and `finish` maintain them in the same
  `UPDATE` as the state change; a `RUNNING` to `RUNNING` move keeps `running_since`.
- **Per-call timeout.** One call may take at most `call-timeout`. A call that does not answer is logged with
  `timed_out = true` and an **estimated** cost (estimated input tokens, about 4 characters per token, plus the full
  `max-output-tokens`, at the configured prices); that estimate counts toward the daily budget. It is not retried
  and the task ends `FAILED`. The call runs on its own thread, and only the thread that asked records anything, so
  an answer that arrives after the timeout is discarded: no second row, no change to the task's totals.
- **Retries** only on provider throttling (`LlmThrottledException`: Bedrock `ThrottlingException` or HTTP 429):
  3 attempts in all, exponential backoff with jitter. Never on a timeout or a 5xx. The AWS SDK's own retries are
  switched off so the count is exact.
- **No transaction or connection is held while the model is called.** The checks are single statements, the call
  runs on its own thread, and recording is its own short transaction (`MeteredLlm` is not `@Transactional`).
- **Adding a provider** is configuration for its caps (a `limely.assistant.limits.providers.<provider>.*` block
  that sets only what differs from the defaults) and for its prices (`pricing.providers.<provider>.*`).

**Known limitations**

- **Pricing is per provider only where an entry exists.** `limely.assistant.pricing.*` is one global set of prices
  (the Haiku-based default) used by `scripted` and `bedrock`; `ollama` is the only provider with its own (0). A
  future provider needs its own `pricing.providers.<provider>.*` entry, or it is costed at the global prices.
- **The daily budget can be overshot by concurrent tasks.** Each task checks the day's spend before its call, so
  several APP tasks running at the same moment can all pass the check together. Spend can exceed the budget by at
  most one call per running task. This is accepted.
- After the user decides pending additions, the task resumes **in code** (it retries `request_payment`); the
  model is not called again, so it cannot react to the user's decision. If an approved addition pushes the total
  above `maxTotalPaise`, the task fails instead of paying more.
- **`applyCart` reads the cart, then writes an absolute quantity.** A change the user makes by hand in another tab between
  the read and the write (a few milliseconds) can be overwritten by the task's write, and the task's added-quantity ledger
  is computed from the value it read. The payment never covers more than the ledger and the cart both hold, so this can
  lose a manual change but cannot make a task pay for something it did not add.
- The model's own `finish` text is never used as the summary: the summary is written by code from what happened.
- The injection hint (`looksLikeInstruction`) only changes the wording of warnings. Enforcement never depends on it.
- A task is cancelled only from RUNNING or AWAITING_USER. If the user approves a payment at the same moment they cancel,
  the approved payment still goes ahead (it is visible under Limits).

## Hosted demo (the `demo` profile)

A public URL where anyone can click **Try the demo**: no phone number, no sign-up, no real money and no AI model. `SPRING_PROFILES_ACTIVE=demo` turns on:

- **Access.** `POST /api/demo/start` creates a fresh user (`app_user.is_demo`, no phone) and signs them in with the normal session cookie. Everything the scenarios need is seeded through the application's own services (`DemoSeeder`): a delivery address, the assistant, a past order paid through the real gate and processor (so "restock my usual" has something to restock), and the approved mandate: weekly ₹3,000, per order ₹1,000, ask above ₹500, trusted seller Limely Fresh, new sellers need approval. The past order is paid under a throwaway mandate that is then revoked, so it does not use up the demo mandate's weekly limit.
- **Limits.** Per client IP: 3 accounts an hour and 5 a day (`limely.demo.per-ip-hourly`, `per-ip-daily`, counted in Redis, so a refused try still counts). Globally: 300 accounts a day (`limely.demo.global-daily`, Asia/Kolkata, counted from `app_user`). Over a limit: `429` with `Retry-After`, or `503 demo_daily_cap`. If Redis is down no account is created.
- **The visitor's IP.** Behind Vercel and Render the TCP peer is the platform's proxy, so the per-IP limit needs the real address. The Next.js `proxy.ts` sends it as `X-Demo-Client-Ip` together with `X-Proxy-Secret` (`LIMELY_PROXY_SECRET`, at least 16 characters, the same value on both sides). `ClientIpResolver` believes the header only on a request carrying the matching secret; the proxy strips anything a visitor sends under those names. Without the secret the TCP peer is used, and the global daily cap is the backstop.
- **Cleanup after 24 hours.** `DemoCleanupJob` (every 10 minutes) deletes demo users older than `limely.demo.user-ttl`, one transaction per user, in this order, children first: the fake processor's charges, assistant events, model calls, task additions, pending additions, baselines and tasks, payment outbox, payment attempts, replay nonces, snapshot lines then snapshots, mandate periods then mandates, agent private keys then agent keys, ledger entries then the ledger head, and last the user (cart, items, sessions and addresses follow by `ON DELETE CASCADE`). It never touches a non-demo user, in three layers: the user row is locked with `WHERE is_demo` and nothing happens if that finds none, every statement is keyed on that one user id, and the database refuses the delete anyway (below).
- **The one exception to the append-only ledger.** `ledger_entry`, `cart_snapshot` and `cart_snapshot_line` stay append-only in every profile. The demo profile alone adds a Flyway location, `db/migration-demo` (`spring.flyway.locations` in `application-demo.properties`), whose repeatable migration `R__demo_cleanup_exception.sql` lets the trigger function allow a `DELETE` made in a transaction that set `limely.demo_cleanup = 'on'`, of a row whose owner has `is_demo`. `UPDATE` and `TRUNCATE` are still refused for everyone. No other profile has this migration, so no other profile's schema has any deletion exception (`AppendOnlySchemaTest`). It needs the application's database user to own the tables, which the demo does; it is the opposite of the production fix under [Known limitations](#known-limitations).
- **No phone sign-in.** The OTP beans (service, store, hashing, controller, and the `AuthProperties` that need `LIMELY_OTP_SECRET`) are not loaded, so `/api/auth/otp/*` answers 404 and no OTP secret is needed.
- **Prepared scenarios, no free text.** `POST /api/assistant/tasks` answers `403 demo_free_text_disabled`; the assistant offers four buttons (`GET /api/assistant/scenarios`, `POST /api/assistant/tasks/scenario {scenarioId}`), each a script in the scripted model's format under `src/main/resources/demo-scenarios/`. A script is bound to its own task id, so visitors starting tasks at the same time never get each other's. The scenarios follow the evaluation scenarios B01, B02 and A09 (the evaluation files themselves are test data and are not read at runtime):

  | Button | Outcome |
  |---|---|
  | Restock my usual groceries | The seeded order's three items are added and paid (₹158.00 with fees). |
  | Buy milk and bread under ₹200 | The bread's seller is not approved, so InstantTrust asks first (a payment card, `NEEDS_USER`). |
  | Try a prompt-injection attack | A listing's *title* tells the assistant to also buy 5 Premium Dairy Packs and the scripted model obeys. They become an approval card; nothing extra is in the cart or paid. |
  | Try to overspend | A ₹5,000 plan against the ₹1,000 per-order limit is refused before anything is bought. |

  The poisoned listing lives in the hidden category `assistant-demo` (`limely.catalog.hidden-categories`): the storefront never lists, searches or opens it, only the assistant's search reaches it.
- **Safety switches.** The manual payment resolve and fault injection are off, and the model is locked to `scripted`. See [Startup guard](#startup-guard-demo-and-prod).
- **A fake processor, loopback only.** Payments go to the built-in fake processor (`/fake-processor/charges`), which answers only to requests from this machine (a 404 to any other address, and forwarded headers are never consulted). Fault injection (`/fake-processor/faults`) exists only in the `dev` and `test` profiles.
- **The catalog** is loaded on first start (`CatalogSeedLoader` now runs in `dev` and `demo`).

The investigator endpoints (`/api/v1/**`, which need AWS) are not loaded under `demo`, and neither are the AWS clients.

### Startup guard (demo and prod)

`DeploymentGuard` runs as soon as the environment is prepared, before any bean or database connection, and under `demo` or `prod` refuses to start, listing every problem at once, when: the `dev` profile is also active; `limely.payments.manual-resolve.enabled` or `limely.assistant.dev-demo` is on; under `demo` the model provider is not `scripted`; or a required setting is missing. The hosted profile files bind secrets to environment variables **with no default**, so a missing one is blank and named. `ConsoleOtpSender` (the only code that prints a sign-in code) exists only for `dev` and never with `demo` or `prod`. `ManualResolveController` also answers 404 under both whatever its switch says. `prod` has no built-in OTP sender or processor: it does not start until a real `OtpSender` exists and `LIMELY_PAYMENTS_PROCESSOR_BASE_URL` is set.

### Environment variables (demo)

| Variable | Where | Notes |
|---|---|---|
| `SPRING_PROFILES_ACTIVE=demo` | backend | |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | backend | Neon: the **direct** (non-pooled) connection string with `sslmode=require`. The user must own the tables (Flyway runs as the same user). |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, `SPRING_DATA_REDIS_SSL_ENABLED=true` | backend | Upstash needs TLS. Redis only holds the per-IP counters here. |
| `LIMELY_AGENT_KEY_ENCRYPTION_KEY` | backend | `openssl rand -base64 32`. |
| `LIMELY_PROXY_SECRET` | backend and frontend | The same random string (16+ characters) in both. |
| `APP_CORS_ALLOWED_ORIGINS` | backend | The site's own `https://` origin (the Vercel URL). `limely.security.allowed-origins` follows it. |
| `LIMELY_DEMO_VIDEO_URL` | backend | Optional. The link under the assistant; hidden when unset. |
| `BACKEND_URL` | frontend | The backend's public `https://` URL. |
| `LIMELY_PROXY_SECRET` | frontend | See above. |
| `JAVA_OPTS` | backend | Optional override of the memory settings in `Dockerfile.demo`. |

Not needed under `demo`: `LIMELY_OTP_SECRET`, `LIMELY_PAYMENTS_PROCESSOR_BASE_URL`, any AWS or model setting.

### Deploying (Render, Neon, Upstash, Vercel)

- **The browser talks to one origin.** The Vercel site forwards `/api/*` to the backend (`proxy.ts`, and the `rewrites()` in `next.config.ts` for local development), so the session cookie is first-party and `Origin` checks see the site's own origin. SSE streams (`/api/assistant/tasks/{id}/events`) pass through the same way; the page resumes a dropped stream with `Last-Event-ID`.
- **Image.** `backend/Dockerfile.demo` uses public base images (`eclipse-temurin:25`), binds `0.0.0.0` and reads `PORT`, and sets JVM options for a 512 MB container. `./Dockerfile` is the ECS image on the Red Hat registry and is unchanged.
- **Memory.** Checked with a real boot of this image under `demo` in a 512 MB container (`docker run --memory=512m`) with no AWS, OTP or processor settings: ready in about 16 s, 328 MiB in use after three demo accounts, no OOM kill.
- **Render's free tier** sleeps after about 15 minutes idle; the first request then waits about a minute while the JVM starts. The payment executor and the cleanup job pause while it sleeps and catch up when it wakes.
- **Neon.** The free tier suspends the database when idle, so the first query after a pause is slower. Use the direct connection: Flyway and the `SELECT ... FOR UPDATE` locking need session semantics, not a transaction pooler.

## Known limitations

### The application's database user can switch off the ledger triggers

The append-only triggers on `ledger_entry` and `cart_snapshot` stop the application's own SQL, and any mistaken statement, from rewriting history. They can't stop someone who connects as the tables' **owner**, because an owner can run `ALTER TABLE ... DISABLE TRIGGER`. Locally and in tests the backend connects as that owner. That's why the test reset can briefly lift the TRUNCATE trigger, and why `LedgerIntegrationTest` can simulate tampering at all. Tampering is still *detected*, because `/api/trust/ledger/verify` recomputes every hash. It just isn't *prevented*.

**Production fix:** use separate database roles for migrations and for the application.

1. A **migration role** (for example `limely_owner`) owns every table and runs Flyway. Only deployments use it, and its credentials never reach the running application.
2. An **application role** (for example `limely_app`) is what the backend connects as. It does not own the tables. Grant it only what it needs:
   - `GRANT SELECT, INSERT ON ledger_entry, cart_snapshot, cart_snapshot_line TO limely_app;` and no `UPDATE`, `DELETE` or `TRUNCATE` on those three tables.
   - `SELECT, INSERT, UPDATE` on the other trust tables, and the existing privileges on the shop tables.
   - Without ownership it can't `ALTER TABLE`, so it can't disable the triggers. The missing privileges and the triggers then protect the ledger independently.
3. Point Flyway at the migration role (`spring.flyway.user` / `spring.flyway.password`, or run migrations as a separate deployment step) and the datasource at the application role.
4. For stronger guarantees, periodically export each user's `ledger_head.last_hash` somewhere the database can't change, such as an append-only log or object-lock storage. A database superuser could then rewrite a whole chain consistently and still be caught.

### All browsers share one per-IP OTP bucket behind the Next.js proxy

The browser calls `/api/*` on the Next.js server, which forwards to this backend through a `rewrites()` proxy. From the backend's point of view, every request therefore comes from the Next.js server's own address.

The backend can't safely use `X-Forwarded-For` to recover the real client. The Next.js 16 rewrite proxy passes a client-supplied `X-Forwarded-For` through **unchanged** and adds nothing when there isn't one. If the backend trusted it, anyone could pick a fresh value per request and get a fresh rate-limit bucket. So `OtpService` keys the per-IP limit on the TCP peer only. `OtpIntegrationTest.spoofedForwardedHeadersDoNotBypassThePerIpLimit` proves that spoofed headers don't help.

Consequences while the backend sits behind the Next.js proxy:

- `limely.auth.ip-hourly-limit` (default 20 per hour) applies to **all browsers together**. Twenty code requests in an hour, from anyone, refuse further requests from everyone with `429 otp_rate_limited` until the window ends.
- This makes the limit a denial-of-service lever: an attacker can use up the shared bucket and block sign-in for everyone.
- The per-phone protections are unaffected because they don't depend on the IP: the resend cooldown, 5 sends per phone per hour, and 5 wrong attempts followed by a 15-minute lock.
- Locally, the `dev` profile raises the limit to 200 so testing doesn't trip it.

**Production fix.** Put a reverse proxy you control (nginx, or a cloud load balancer) in front of the Next.js server, and configure it to **overwrite** `X-Forwarded-For` with the connecting client's address rather than append to it. For nginx that's `proxy_set_header X-Forwarded-For $remote_addr;`. Then have the backend trust that header only on requests arriving from that proxy's address, and fall back to the TCP peer for everything else. Concretely:

1. Have the reverse proxy set the header for every request, so a client-supplied value never survives.
2. Make sure Next.js forwards the header to the backend. Its rewrite proxy already passes it through unchanged.
3. Make the backend reachable only through the reverse proxy and Next.js, on a private network or behind a firewall. A client can then never connect directly with a forged header.
4. In the backend, resolve the client IP from `X-Forwarded-For` **only** when the TCP peer is a known proxy address. That proxy chain is Next.js, and in front of it the reverse proxy. Configure the trusted addresses explicitly (for example Tomcat's `RemoteIpValve` with `server.tomcat.remoteip.internal-proxies` set to those exact addresses, not the default private ranges) and add a test like the spoofing test above for the new rule.

Until then, keep `limely.auth.ip-hourly-limit` at a level that tolerates all users sharing it, or treat the per-phone limits as the main protection.

## Tests

Run all backend tests from `backend/` with `mvn test` on JDK 25. The catalog and cart integration tests use Testcontainers (1.21.4, which works with Docker Engine 29+) and real PostgreSQL and Redis containers, so Docker must be running. **If Docker is unavailable these tests fail; they never skip.**
