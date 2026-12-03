// @vitest-environment jsdom
import { cleanup, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OrdersView } from "@/components/orders/orders-view";
import type { OrderPage, OrderSummary } from "@/lib/orders";

const params = vi.hoisted(() => ({ current: new URLSearchParams() }));
vi.mock("next/navigation", () => ({ useSearchParams: () => params.current }));

function order(id: string, payer: "USER" | "AGENT", label: string, totalPaise: number): OrderSummary {
  return { id, payer, payerLabel: label, totalPaise, itemCount: 2, paidAt: "2026-12-03T10:00:00Z" };
}

const ME = order("o-me", "USER", "You", 13_900);
const ASSISTANT = order("o-bot", "AGENT", "Limely Assistant", 25_000);

let asked: string[];
let pages: Record<string, OrderPage>;

beforeEach(() => {
  asked = [];
  params.current = new URLSearchParams();
  pages = {};
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string) => {
      asked.push(url);
      const page = pages[url];
      return page
        ? new Response(JSON.stringify(page), { status: 200 })
        : new Response(JSON.stringify({}), { status: 500 });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("OrdersView", () => {
  it("lists every paid order with a badge for who paid, and has All / Agents / Me chips", async () => {
    pages["/api/orders?payer=all&limit=20"] = { orders: [ASSISTANT, ME], nextBefore: null };
    render(<OrdersView />);

    const items = await screen.findAllByRole("listitem");
    expect(items).toHaveLength(2);
    expect(within(items[0]).getByText("Limely Assistant")).toBeTruthy();
    expect(within(items[1]).getByText("You")).toBeTruthy();
    const filter = screen.getByRole("navigation", { name: "Filter orders" });
    expect(within(filter).getAllByRole("link").map((l) => l.textContent)).toEqual(["All", "Agents", "Me"]);
    expect(within(filter).getByRole("link", { name: "All" }).getAttribute("aria-current")).toBe("page");
    expect(screen.queryByRole("button", { name: "Load more" })).toBeNull();
  });

  it("the filter in the URL decides which set is asked for", async () => {
    params.current = new URLSearchParams("payer=me");
    pages["/api/orders?payer=me&limit=20"] = { orders: [ME], nextBefore: null };
    render(<OrdersView />);

    expect(await screen.findAllByRole("listitem")).toHaveLength(1);
    expect(asked).toEqual(["/api/orders?payer=me&limit=20"]);
    expect(screen.getByRole("link", { name: "Me" }).getAttribute("aria-current")).toBe("page");
  });

  it("Load more asks for the next page by cursor and appends it", async () => {
    pages["/api/orders?payer=all&limit=20"] = { orders: [ASSISTANT], nextBefore: "123.abc" };
    pages["/api/orders?payer=all&limit=20&before=123.abc"] = { orders: [ME], nextBefore: null };
    const user = userEvent.setup();
    render(<OrdersView />);

    await user.click(await screen.findByRole("button", { name: "Load more" }));

    await waitFor(() => expect(screen.getAllByRole("listitem")).toHaveLength(2));
    expect(asked).toEqual(["/api/orders?payer=all&limit=20", "/api/orders?payer=all&limit=20&before=123.abc"]);
    expect(screen.queryByRole("button", { name: "Load more" })).toBeNull();
  });

  it("says so when there are no orders", async () => {
    params.current = new URLSearchParams("payer=agents");
    pages["/api/orders?payer=agents&limit=20"] = { orders: [], nextBefore: null };
    render(<OrdersView />);

    expect(await screen.findByText("No orders yet")).toBeTruthy();
    expect(screen.getByText("No agent has paid for an order yet.")).toBeTruthy();
  });
});
