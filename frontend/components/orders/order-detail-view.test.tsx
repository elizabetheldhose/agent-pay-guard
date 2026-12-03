// @vitest-environment jsdom
import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OrderDetailView } from "@/components/orders/order-detail-view";
import type { OrderDetail } from "@/lib/orders";

const nav = vi.hoisted(() => ({ search: new URLSearchParams() }));
vi.mock("next/navigation", () => ({
  useParams: () => ({ id: "o-1" }),
  useSearchParams: () => nav.search,
}));

const HASH = "3fa9c21b77d0aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
const ORDER: OrderDetail = {
  id: "o-1",
  payer: "AGENT",
  payerLabel: "Limely Assistant",
  status: "PAID",
  placedAt: "2026-12-03T10:00:00Z",
  paidAt: "2026-12-03T10:00:03Z",
  lines: [{ slug: "carrot", name: "Carrot", quantity: 2, unitPricePaise: 5_000, lineTotalPaise: 10_000 }],
  itemTotalPaise: 10_000,
  deliveryFeePaise: 3_000,
  handlingFeePaise: 900,
  totalPaise: 13_900,
  ledger: [
    { seq: 1, type: "CHECKOUT_STARTED", createdAt: "2026-12-03T10:00:00Z", hash: HASH },
    { seq: 2, type: "PAYMENT_EXECUTING", createdAt: "2026-12-03T10:00:01Z", hash: HASH },
    { seq: 3, type: "PAYMENT_SUCCEEDED", createdAt: "2026-12-03T10:00:02Z", hash: HASH },
    { seq: 4, type: "PAYMENT_CART_CLEARED", createdAt: "2026-12-03T10:00:03Z", hash: HASH },
  ],
};

let verify: { status: number; body: unknown };

beforeEach(() => {
  nav.search = new URLSearchParams();
  verify = { status: 200, body: { valid: true, entries: 4, firstBrokenSeq: null } };
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string) =>
      url === "/api/orders/o-1"
        ? new Response(JSON.stringify(ORDER), { status: 200 })
        : url === "/api/trust/ledger/verify"
          ? new Response(JSON.stringify(verify.body), { status: verify.status })
          : new Response("{}", { status: 404 }),
    ),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("OrderDetailView", () => {
  it("shows items, the bill, payer, status, and the audit trail in order with a shortened hash", async () => {
    render(<OrderDetailView />);

    expect(await screen.findByText("Carrot")).toBeTruthy();
    expect(screen.getByText(/Qty 2/)).toBeTruthy();
    expect(screen.getAllByText("Limely Assistant").length).toBeGreaterThan(0);
    expect(screen.getByText("Paid")).toBeTruthy();
    expect(screen.getByText("Total paid")).toBeTruthy();

    const trail = screen.getByRole("region", { name: "Audit trail" });
    const steps = within(trail).getAllByRole("listitem");
    expect(steps.map((li) => li.querySelector("p")?.textContent)).toEqual([
      "You started checkout",
      "Payment started",
      "Payment succeeded",
      "Paid items taken out of your cart",
    ]);
    expect(within(trail).getAllByText("3fa9c21b")).toHaveLength(4);
    expect(trail.textContent).not.toContain(HASH);
    expect(await within(trail).findByText("Chain verified")).toBeTruthy();
  });

  it("says so, in words, when the chain is broken", async () => {
    verify = { status: 200, body: { valid: false, entries: 4, firstBrokenSeq: 3 } };
    render(<OrderDetailView />);
    expect(await screen.findByText("Chain broken at #3")).toBeTruthy();
    expect(screen.queryByText("Chain verified")).toBeNull();
  });

  it("does not claim the chain is verified when the check could not run", async () => {
    verify = { status: 500, body: {} };
    render(<OrderDetailView />);
    expect(await screen.findByText("Chain check unavailable")).toBeTruthy();
    expect(screen.queryByText("Chain verified")).toBeNull();
  });

  it("?placed=1 shows the confirmation: Order placed, amount, arrival, and exactly two buttons", async () => {
    nav.search = new URLSearchParams("placed=1");
    render(<OrderDetailView />);

    expect(await screen.findByText("Order placed")).toBeTruthy();
    expect(screen.getByText("₹139.00")).toBeTruthy();
    expect(screen.getByText("Arriving in 12 min")).toBeTruthy();
    expect(screen.getByRole("link", { name: "View order details" }).getAttribute("href")).toBe("/orders/o-1");
    expect(screen.getByRole("link", { name: "Back to shop" }).getAttribute("href")).toBe("/");
    expect(screen.queryByText("Audit trail")).toBeNull();
  });
});
