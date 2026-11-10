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

InstantTrust lets an AI shopping agent pay **only** within limits the user approved. In this version nothing is actually paid: an approved attempt just stays `APPROVED`, and its amount is reserved against the week's budget. All money is integer paise, and every decision is made on the server.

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
  5. `NEW_SELLER` or `ASK_ABOVE`: the attempt becomes `NEEDS_USER` and nothing is reserved.

  If every check passes, the attempt is `APPROVED` and the amount is reserved in the same transaction. When the user approves a `NEEDS_USER` attempt, the server re-runs step 4 under the same locks.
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

**Lock order** (documented in `MandateRepository`): `agent_key` → `payment_attempt` → `mandate` (FOR SHARE in the gate) → `cart_snapshot` → `mandate_period` → `ledger_head`. No trust path locks `app_user` or a cart.

**Endpoints.** These use the session cookie and the Origin check:

- `POST|GET /api/trust/agents`
- `POST /api/trust/agents/{id}/revoke`
- `GET /api/trust/sellers`
- `POST /api/trust/mandates/preview`
- `POST|GET /api/trust/mandates`
- `POST /api/trust/mandates/{id}/revoke`
- `GET /api/trust/attempts?state=NEEDS_USER`
- `POST /api/trust/attempts/{id}/approve|decline`
- `GET /api/trust/ledger`
- `GET /api/trust/ledger/verify`

The agent endpoints are `POST /api/trust/cart-snapshots` and `POST /api/trust/attempts`, with the headers `X-Agent-Id`, `X-Signature` and `Idempotency-Key`. For manual testing, use the dev agent in `tools/dev-agent/` (see its README).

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
