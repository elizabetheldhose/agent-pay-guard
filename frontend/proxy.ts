import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";

/**
 * The browser only ever talks to this site: every `/api/*` request is forwarded to the backend from here, so the
 * session cookie stays first-party and the backend sees one origin.
 *
 * On the hosted demo the backend limits "Try the demo" per visitor, but it only sees this server's address. So when
 * LIMELY_PROXY_SECRET is set, the visitor's IP (which the platform puts in `x-real-ip` / `x-forwarded-for` for the
 * request it received from the visitor) is passed on in `X-Demo-Client-Ip`, together with the secret. The backend
 * believes that header only on a request that carries the matching secret. Anything a visitor sends under those two
 * names is removed first, so it can never be forged.
 *
 * Without the secret (local development) nothing is added, and the `/api` rewrite in next.config.ts does the
 * forwarding as before.
 */
export const SECRET_HEADER = "x-proxy-secret";
export const IP_HEADER = "x-demo-client-ip";

export function proxy(request: NextRequest) {
  const headers = new Headers(request.headers);
  headers.delete(SECRET_HEADER);
  headers.delete(IP_HEADER);

  const secret = process.env.LIMELY_PROXY_SECRET?.trim();
  const backend = process.env.BACKEND_URL?.trim().replace(/\/+$/, "");
  if (!secret || !backend) {
    return NextResponse.next({ request: { headers } });
  }

  const forwardedFor = request.headers.get("x-forwarded-for")?.split(",")[0]?.trim();
  const clientIp = request.headers.get("x-real-ip")?.trim() || forwardedFor;
  headers.set(SECRET_HEADER, secret);
  if (clientIp) headers.set(IP_HEADER, clientIp);

  const { pathname, search } = request.nextUrl;
  return NextResponse.rewrite(new URL(`${backend}${pathname}${search}`), { request: { headers } });
}

export const config = {
  matcher: "/api/:path*",
};
