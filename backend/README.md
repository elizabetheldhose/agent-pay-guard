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

## Tests

Run all backend tests from `backend/` with `mvn test`. Catalog integration tests use Testcontainers and a real PostgreSQL container, so Docker must be available. The integration suite skips when Docker is unavailable.
