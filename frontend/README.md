# Limely frontend

Next.js 16 App Router storefront with the existing fraud investigator available at `/console`.

## Run locally

1. From the repository root, copy `.env.example` to `.env` and set `POSTGRES_PASSWORD`.
2. Start PostgreSQL with `docker compose up -d`.
3. From `backend/`, start the Spring service with the `dev` profile: `mvn spring-boot:run -Dspring-boot.run.profiles=dev`.
4. From `frontend/`, install dependencies with `npm ci`, then run `npm run dev`.

The frontend server uses `BACKEND_URL` for server-side catalog fetches and for the same-origin `/api/*` rewrite. It defaults to `http://localhost:8080`; set `BACKEND_URL` before starting `next dev` and before running `next build` for a different backend (Next.js records rewrite destinations during the build). The rewrite includes the full `/api` path, including the investigator endpoints. `compress: false` keeps streaming investigator chat responses uncompressed.

Open `http://localhost:3000` for the shop and `http://localhost:3000/console` for the investigator. The root shop renders categories and products from the catalog API; its assistant, orders, and limits screens are placeholders.

## Checks

- `npm run lint`
- `npm run build`
