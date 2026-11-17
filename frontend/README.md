# Limely frontend

Next.js 16 App Router storefront with the existing fraud investigator available at `/console`.

## Run locally

Requires Node 24.13+ (jsdom is pinned to 26.1.0 because newer versions need Node 24.15+).

1. From the repository root, copy `.env.example` to `.env` and set `POSTGRES_PASSWORD`.
2. Start PostgreSQL with `docker compose up -d`.
3. From `backend/`, start the Spring service with the `dev` profile: `mvn spring-boot:run -Dspring-boot.run.profiles=dev`.
4. From `frontend/`, install dependencies with `npm ci`, then run `npm run dev`.

The frontend server uses `BACKEND_URL` for server-side catalog fetches and for the same-origin `/api/*` rewrite. It defaults to `http://localhost:8080`; set `BACKEND_URL` before starting `next dev` and before running `next build` for a different backend (Next.js records rewrite destinations during the build). The rewrite includes the full `/api` path, including the investigator endpoints. `compress: false` keeps streaming investigator chat responses uncompressed.

Open `http://localhost:3000` for the shop and `http://localhost:3000/console` for the investigator. The root shop renders categories and products from the catalog API; its assistant, orders, limits, and checkout screens are placeholders.

## Guest cart

The cart works without signing in. Browser cart calls use the same-origin `/api/cart` rewrite, so the backend's HttpOnly `limely_sid` cookie is sent and set automatically. `CartProvider` (`components/cart/cart-provider.tsx`) loads `GET /api/cart` once and wraps the whole app.
- **Steppers:** each "Add" button becomes a `− qty +` stepper and is disabled while its request is in flight.
- **Conflicts:** a 409 (the cart changed in another tab) reloads the cart and shows a short message.
- **Totals:** the bill comes from the server, in integer paise; the frontend does no price math.
- **Pages:** `/product/[slug]` (product detail) and `/cart` (lines, price-change notes, savings, bill, "Proceed to pay" linking to the `/checkout` placeholder).

## Checks

- `npm run lint`
- `npm run build`
