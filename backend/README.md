# Limely backend

Spring Boot 3.4 service containing the existing investigator endpoints and the catalog API. Catalog persistence uses PostgreSQL 16, Flyway migrations, and DTO-only responses. Investigator behavior and route paths are unchanged.

## Local PostgreSQL and dev seed

The Maven compiler is configured for Java 25; use a JDK 25 installation to run the commands below.

1. From the repository root, copy `.env.example` to `.env` and set a local-only `POSTGRES_PASSWORD`.
2. Start the database: `docker compose up -d`.
3. From `backend/`, run the backend with the dev profile: `mvn spring-boot:run -Dspring-boot.run.profiles=dev`.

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

## Tests

Run all backend tests from `backend/` with `mvn test` on JDK 25. The catalog and cart integration tests use Testcontainers (1.21.4, which works with Docker Engine 29+) and a real PostgreSQL container, so Docker must be running. **If Docker is unavailable these tests fail; they never skip.**
