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

**Origin check (CSRF).** `POST`, `PATCH`, `PUT` and `DELETE` under `/api/**` need an `Origin` header from `limely.security.allowed-origins`, which defaults to the CORS origins. Requests without one get `403`. The investigator's `/api/v1/**` is exempt.

## Known limitations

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
