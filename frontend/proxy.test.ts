import { NextRequest } from "next/server";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { IP_HEADER, SECRET_HEADER, proxy } from "@/proxy";

const BACKEND = "https://limely-backend.example.com";

function request(headers: Record<string, string> = {}) {
  return new NextRequest("https://demo.example.com/api/demo/start?x=1", { method: "POST", headers });
}

/** What the backend will receive for a request header, as Next encodes it on the response. */
function sent(response: Response, name: string) {
  return response.headers.get(`x-middleware-request-${name}`);
}

beforeEach(() => {
  delete process.env.LIMELY_PROXY_SECRET;
  delete process.env.BACKEND_URL;
});
afterEach(() => {
  delete process.env.LIMELY_PROXY_SECRET;
  delete process.env.BACKEND_URL;
});

describe("the /api proxy with a proxy secret", () => {
  beforeEach(() => {
    process.env.LIMELY_PROXY_SECRET = "a-long-shared-secret-value";
    process.env.BACKEND_URL = `${BACKEND}/`;
  });

  it("forwards to the backend and names the visitor with the secret", () => {
    const response = proxy(request({ "x-real-ip": "203.0.113.9" }));

    expect(response.headers.get("x-middleware-rewrite")).toBe(`${BACKEND}/api/demo/start?x=1`);
    expect(sent(response, SECRET_HEADER)).toBe("a-long-shared-secret-value");
    expect(sent(response, IP_HEADER)).toBe("203.0.113.9");
  });

  it("falls back to the first x-forwarded-for address", () => {
    const response = proxy(request({ "x-forwarded-for": "198.51.100.4, 10.0.0.1" }));

    expect(sent(response, IP_HEADER)).toBe("198.51.100.4");
  });

  it("never lets a visitor choose the IP or supply the secret", () => {
    const response = proxy(request({ "x-real-ip": "203.0.113.9", [IP_HEADER]: "1.2.3.4", [SECRET_HEADER]: "guess" }));

    expect(sent(response, IP_HEADER)).toBe("203.0.113.9");
    expect(sent(response, SECRET_HEADER)).toBe("a-long-shared-secret-value");
  });
});

describe("the /api proxy without a proxy secret (local development)", () => {
  it("adds nothing, leaves forwarding to the rewrite in next.config.ts, and strips forged headers", () => {
    const response = proxy(request({ [IP_HEADER]: "1.2.3.4", [SECRET_HEADER]: "guess", "x-real-ip": "203.0.113.9" }));

    expect(response.headers.get("x-middleware-rewrite")).toBeNull();
    expect(response.headers.get("x-middleware-next")).toBe("1");
    expect(sent(response, IP_HEADER)).toBeNull();
    expect(sent(response, SECRET_HEADER)).toBeNull();
    expect(response.headers.get("x-middleware-override-headers")).not.toContain(IP_HEADER);
  });

  it("does nothing special when the secret is set but no backend is configured", () => {
    process.env.LIMELY_PROXY_SECRET = "a-long-shared-secret-value";

    const response = proxy(request({ "x-real-ip": "203.0.113.9" }));

    expect(response.headers.get("x-middleware-rewrite")).toBeNull();
    expect(sent(response, SECRET_HEADER)).toBeNull();
  });
});
