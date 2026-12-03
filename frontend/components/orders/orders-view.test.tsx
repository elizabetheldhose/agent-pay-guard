// @vitest-environment jsdom
import { cleanup, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OrdersView } from "@/components/orders/orders-view";
import type { OrderPage, OrderSummary } from "@/lib/orders";

const params = vi.hoisted(() => ({ current: new URLSearchParams() }));
const router = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock("next/navigation", () => ({ useSearchParams: () => params.current, useRouter: () => router }));

function order(id: string, payer: "USER" | "AGENT", label: string, totalPaise: number): OrderSummary {
  return { id, payer, payerLabel: label, totalPaise, itemCount: 2, paidAt: "2026-12-03T10:00:00Z" };
}

const ME = order("o-me", "USER", "You", 13_900);
const ASSISTANT = order("o-bot", "AGENT", "Limely Assistant", 25_000);

let asked: string[];
let pages: Record<string, OrderPage>;

beforeEach(() => {
  asked = [];
  router.replace.mockReset();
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
    const filter = screen.getByRole("group", { name: "Filter orders" });
    expect(within(filter).getAllByRole("button").map((b) => b.textContent)).toEqual(["All", "Agents", "Me"]);
    expect(within(filter).getByRole("button", { name: "All" }).getAttribute("aria-pressed")).toBe("true");
    expect(within(filter).getByRole("button", { name: "Me" }).getAttribute("aria-pressed")).toBe("false");
    expect(screen.queryByRole("button", { name: "Load more" })).toBeNull();
  });

  it("the filter in the URL decides which set is asked for", async () => {
    params.current = new URLSearchParams("payer=me");
    pages["/api/orders?payer=me&limit=20"] = { orders: [ME], nextBefore: null };
    render(<OrdersView />);

    expect(await screen.findAllByRole("listitem")).toHaveLength(1);
    expect(asked).toEqual(["/api/orders?payer=me&limit=20"]);
    expect(screen.getByRole("button", { name: "Me" }).getAttribute("aria-pressed")).toBe("true");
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

  it("the chips set ?payer= in the URL (and All clears it)", async () => {
    params.current = new URLSearchParams("payer=me");
    pages["/api/orders?payer=me&limit=20"] = { orders: [ME], nextBefore: null };
    const user = userEvent.setup();
    render(<OrdersView />);
    await screen.findAllByRole("listitem");

    await user.click(screen.getByRole("button", { name: "Agents" }));
    expect(router.replace).toHaveBeenLastCalledWith("/orders?payer=agents");
    await user.click(screen.getByRole("button", { name: "All" }));
    expect(router.replace).toHaveBeenLastCalledWith("/orders");
    await user.click(screen.getByRole("button", { name: "Me" }));
    expect(router.replace).toHaveBeenLastCalledWith("/orders?payer=me");
  });

  it("each card shows date, item count, total, a Paid status and the payer badge; thumbnails cap at 3 then +N", async () => {
    pages["/api/orders?payer=all&limit=20"] = {
      orders: [{ ...ASSISTANT, itemCount: 7, previewSlugs: ["a", "b", "c", "d"] }, { ...ME, itemCount: 1 }],
      nextBefore: null,
    };
    render(<OrdersView />);

    await screen.findAllByRole("listitem");
    const [first, second] = screen.getAllByRole("link").filter((a) => a.getAttribute("href")?.startsWith("/orders/"));
    expect(within(first).getByText("7 items")).toBeTruthy();
    expect(within(first).getByText("₹250.00")).toBeTruthy();
    expect(within(first).getByText("Paid")).toBeTruthy();
    expect(within(first).getByText("Limely Assistant")).toBeTruthy();
    expect(within(first).getByText(/\+4/)).toBeTruthy(); // 7 items, 3 thumbnails shown
    expect(within(first).getByRole("list", { name: "Item pictures" }).querySelectorAll("li")).toHaveLength(4);
    expect(within(second).getByText("1 item")).toBeTruthy();
    expect(within(second).queryByRole("list", { name: "Item pictures" })).toBeNull(); // none sent, none invented
  });

  it.each([
    ["all", "Orders you or Limely Assistant pay for will show up here.", "Start shopping", "/"],
    ["agents", "No assistant orders yet. Ask the assistant to restock your groceries.", "Ask Limely Assistant", "/assistant"],
    ["me", "You haven’t paid for an order yourself yet.", "Start shopping", "/"],
  ])("empty state for %s", async (filter, text, action, href) => {
    params.current = new URLSearchParams(filter === "all" ? "" : `payer=${filter}`);
    pages[`/api/orders?payer=${filter}&limit=20`] = { orders: [], nextBefore: null };
    render(<OrdersView />);

    expect(await screen.findByText("No orders yet")).toBeTruthy();
    expect(screen.getByText(text)).toBeTruthy();
    expect(screen.getByRole("link", { name: action }).getAttribute("href")).toBe(href);
  });
});
