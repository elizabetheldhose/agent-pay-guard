// @vitest-environment jsdom
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { DemoProvider } from "@/components/demo/demo-provider";
import { LoginGate } from "@/components/demo/login-gate";

let nextParam = "next=%2Fassistant";
const replace = vi.fn();
const setUser = vi.fn();
const reloadCart = vi.fn(async () => {});

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace, push: vi.fn() }),
  useSearchParams: () => new URLSearchParams(nextParam),
}));
vi.mock("@/components/auth/auth-provider", () => ({ useAuth: () => ({ setUser }) }));
vi.mock("@/components/cart/cart-provider", () => ({
  useCart: () => ({ cart: null, reload: reloadCart }),
}));

interface Reply {
  status: number;
  body?: unknown;
}
let replies: Record<string, Reply>;
let asked: string[];

beforeEach(() => {
  replies = {};
  asked = [];
  replace.mockClear();
  nextParam = "next=%2Fassistant";
  setUser.mockClear();
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const key = `${init?.method ?? "GET"} ${url}`;
      asked.push(key);
      const reply = replies[key] ?? { status: 404, body: {} };
      return new Response(JSON.stringify(reply.body ?? {}), {
        status: reply.status,
        headers: { "Content-Type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function renderGate() {
  return render(
    <DemoProvider>
      <LoginGate />
    </DemoProvider>,
  );
}

describe("login page on the hosted demo", () => {
  it("offers only Try the demo: no phone field, no OTP", async () => {
    replies["GET /api/demo/config"] = { status: 200, body: { demo: true, videoUrl: null } };
    renderGate();

    expect(await screen.findByRole("button", { name: "Try the demo" })).toBeTruthy();
    expect(screen.queryByLabelText("Mobile number")).toBeNull();
    expect(screen.queryByRole("button", { name: "Get OTP" })).toBeNull();
  });

  it("starts the demo, signs the visitor in and goes on to where they were headed", async () => {
    const user = { id: 7, phoneMasked: null, name: "Demo shopper", email: null, addresses: [] };
    replies["GET /api/demo/config"] = { status: 200, body: { demo: true, videoUrl: null } };
    replies["POST /api/demo/start"] = { status: 201, body: user };
    renderGate();

    await userEvent.click(await screen.findByRole("button", { name: "Try the demo" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/assistant"));
    expect(setUser).toHaveBeenCalledWith(user);
    expect(reloadCart).toHaveBeenCalled();
  });

  it("lands on the assistant when nothing says where the visitor was headed", async () => {
    nextParam = "";
    const user = { id: 7, phoneMasked: null, name: "Demo shopper", email: null, addresses: [] };
    replies["GET /api/demo/config"] = { status: 200, body: { demo: true, videoUrl: null } };
    replies["POST /api/demo/start"] = { status: 201, body: user };
    renderGate();

    await userEvent.click(await screen.findByRole("button", { name: "Try the demo" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/assistant"));
  });

  it("still goes where the visitor was headed when they were sent to sign in", async () => {
    nextParam = "next=%2Fcart";
    replies["GET /api/demo/config"] = { status: 200, body: { demo: true, videoUrl: null } };
    replies["POST /api/demo/start"] = { status: 201, body: { id: 7, phoneMasked: null, name: "D", email: null, addresses: [] } };
    renderGate();

    await userEvent.click(await screen.findByRole("button", { name: "Try the demo" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/cart"));
  });

  it("shows the server's plain message when the limit is reached, and lets the visitor retry", async () => {
    replies["GET /api/demo/config"] = { status: 200, body: { demo: true, videoUrl: null } };
    replies["POST /api/demo/start"] = {
      status: 429,
      body: { detail: "Too many demo accounts from your network this hour. Please try again later.", code: "demo_rate_limited" },
    };
    renderGate();

    await userEvent.click(await screen.findByRole("button", { name: "Try the demo" }));

    expect((await screen.findByRole("alert")).textContent).toContain("Too many demo accounts");
    expect(replace).not.toHaveBeenCalled();
    expect((screen.getByRole("button", { name: "Try the demo" }) as HTMLButtonElement).disabled).toBe(false);
  });
});

describe("login page outside the demo", () => {
  it("is the phone form", async () => {
    replies["GET /api/demo/config"] = { status: 200, body: { demo: false, videoUrl: null } };
    renderGate();

    expect(await screen.findByLabelText("Mobile number")).toBeTruthy();
    // The placeholder describes the field; it must not look like somebody's real number.
    const field = screen.getByLabelText("Mobile number") as HTMLInputElement;
    expect(field.placeholder).toBe("10-digit mobile number");
    expect(field.placeholder).not.toMatch(/[0-9]{4,}/);
    expect(screen.queryByRole("button", { name: "Try the demo" })).toBeNull();
  });

  it("falls back to the phone form when the server cannot be asked", async () => {
    replies["GET /api/demo/config"] = { status: 503, body: {} };
    renderGate();

    expect(await screen.findByLabelText("Mobile number")).toBeTruthy();
  });
});
