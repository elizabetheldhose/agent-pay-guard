// @vitest-environment jsdom
import { cleanup, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CheckoutView } from "@/components/checkout/checkout-view";
import type { Cart } from "@/lib/cart";
import type { CheckoutBlocker, CheckoutPayment } from "@/lib/checkout";

const router = vi.hoisted(() => ({ replace: vi.fn(), push: vi.fn() }));
const cart = vi.hoisted(() => ({ reload: vi.fn(async () => {}) }));
vi.mock("next/navigation", () => ({ useRouter: () => router }));
vi.mock("@/components/cart/cart-provider", () => ({ useCart: () => cart }));

const PAYMENT = "11111111-1111-4111-8111-111111111111";

const CART: Cart = {
  lines: [
    {
      slug: "carrot",
      name: "Carrot",
      unitLabel: "500 g",
      imageUrl: null,
      quantity: 1,
      unitPricePaise: 10_000,
      priceAtAddPaise: 10_000,
      priceChanged: false,
      lineTotalPaise: 10_000,
      mrpPaise: null,
      maxQuantity: 10,
      available: true,
    },
  ],
  bill: {
    itemTotalPaise: 10_000,
    mrpTotalPaise: 10_000,
    deliveryFeePaise: 3_000,
    freeDelivery: false,
    freeDeliveryShortfallPaise: 9_900,
    handlingFeePaise: 900,
    toPayPaise: 13_900,
    savingsPaise: 0,
  },
  itemCount: 1,
  version: 3,
};

function payment(executionState: CheckoutPayment["executionState"]): CheckoutPayment {
  return { paymentId: PAYMENT, payer: "USER", amountPaise: 13_900, executionState, createdAt: "2026-12-03T10:00:00Z" };
}

interface Reply {
  status: number;
  body?: unknown;
}
let replies: Map<string, Reply[]>;
let sent: { key: string; init?: RequestInit }[];

/** The next reply for "METHOD /path"; the last one repeats. */
function reply(key: string, ...list: Reply[]) {
  replies.set(key, list);
}

function preview(blocker: CheckoutBlocker | null = null) {
  reply("GET /api/checkout", { status: 200, body: { cart: CART, blocker } });
}

beforeEach(() => {
  replies = new Map();
  sent = [];
  router.replace.mockReset();
  cart.reload.mockClear();
  window.sessionStorage.clear();
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const key = `${init?.method ?? "GET"} ${url}`;
      sent.push({ key, init });
      const list = replies.get(key) ?? [{ status: 404, body: {} }];
      const next = list.length > 1 ? list.shift()! : list[0];
      return new Response(JSON.stringify(next.body ?? {}), { status: next.status });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const PAY = "Pay ₹139.00";
const posts = () => sent.filter((call) => call.key === "POST /api/checkout");
const headerOf = (call: { init?: RequestInit }, name: string) =>
  (call.init?.headers as Record<string, string> | undefined)?.[name];

describe("CheckoutView", () => {
  it("offers ONE Pay ₹X button, a Demo payment badge, and no card or UPI fields", async () => {
    preview();
    render(<CheckoutView />);

    expect(((await screen.findByRole("button", { name: PAY })) as HTMLButtonElement).disabled).toBe(false);
    expect(screen.getAllByRole("button", { name: /^Pay ₹/ })).toHaveLength(1);
    expect(screen.getByText("Demo payment")).toBeTruthy();
    expect(screen.getByText(/No real money moves/)).toBeTruthy();
    expect(screen.queryByText("Change")).toBeNull();
    expect(screen.queryAllByRole("textbox")).toHaveLength(0);
    expect(document.querySelectorAll("input")).toHaveLength(0);
    expect(screen.getByText("Delivering to Home")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Back to cart" })).toBeTruthy();
  });

  it("'View items' expands a compact list of name, qty and price, and collapses again", async () => {
    preview();
    const user = userEvent.setup();
    render(<CheckoutView />);

    const toggle = await screen.findByRole("button", { name: "View items" });
    expect(toggle.getAttribute("aria-expanded")).toBe("false");
    expect(screen.getByText("1 item")).toBeTruthy();
    const list = () => document.getElementById("checkout-item-list") as HTMLElement;
    expect(list().hidden).toBe(true);

    await user.click(toggle);
    expect(screen.getByRole("button", { name: "Hide items" }).getAttribute("aria-expanded")).toBe("true");
    expect(list().hidden).toBe(false);
    expect(within(list()).getByText("Carrot")).toBeTruthy();
    expect(within(list()).getByText(/Qty 1/)).toBeTruthy();
    expect(within(list()).getByText("₹100.00")).toBeTruthy();
    expect(screen.queryAllByRole("button", { name: /quantity|increase|decrease|remove/i })).toHaveLength(0);

    await user.click(screen.getByRole("button", { name: "Hide items" }));
    expect(list().hidden).toBe(true);
  });

  it("the ⓘ on Delivery and Handling is a keyboard-reachable button that explains the fee", async () => {
    preview();
    const user = userEvent.setup();
    render(<CheckoutView />);

    const delivery = await screen.findByRole("button", { name: "About delivery fee" });
    expect(delivery.getAttribute("aria-expanded")).toBe("false");
    await user.tab(); // reachable by keyboard: walk the tab order until it is focused
    for (let i = 0; i < 12 && document.activeElement !== delivery; i += 1) await user.tab();
    expect(document.activeElement).toBe(delivery);

    await user.keyboard("{Enter}");
    expect(delivery.getAttribute("aria-expanded")).toBe("true");
    expect(screen.getByText(/free on item totals of ₹199.00/i)).toBeTruthy();
    await user.keyboard("{Escape}");
    expect(delivery.getAttribute("aria-expanded")).toBe("false");

    await user.click(screen.getByRole("button", { name: "About handling fee" }));
    expect(screen.getByText(/packing and handling/i)).toBeTruthy();
  });

  it("shows the green 'You save' banner when the cart saves money", async () => {
    reply("GET /api/checkout", {
      status: 200,
      body: { cart: { ...CART, bill: { ...CART.bill, savingsPaise: 2_500 } }, blocker: null },
    });
    render(<CheckoutView />);
    expect(await screen.findByText(/You save ₹25\.00 on this order/)).toBeTruthy();
  });

  it("an empty cart says so and offers Back to shop", async () => {
    reply("GET /api/checkout", { status: 200, body: { cart: { ...CART, lines: [], itemCount: 0 }, blocker: null } });
    render(<CheckoutView />);
    expect(await screen.findByText("Your cart is empty")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Back to shop" }).getAttribute("href")).toBe("/");
    expect(screen.queryByRole("button", { name: /^Pay/ })).toBeNull();
  });

  it("when the backend refuses (the cart changed), Pay stays off until the preview is reloaded", async () => {
    preview();
    reply("POST /api/checkout", { status: 409, body: { detail: "Your cart changed." } });
    const user = userEvent.setup();
    render(<CheckoutView />);

    await user.click(await screen.findByRole("button", { name: PAY }));
    expect(await screen.findByText(/Your cart changed\./)).toBeTruthy();
    expect((screen.getByRole("button", { name: PAY }) as HTMLButtonElement).disabled).toBe(true);

    await user.click(screen.getByRole("button", { name: "Reload preview" }));
    await waitFor(() => expect((screen.getByRole("button", { name: PAY }) as HTMLButtonElement).disabled).toBe(false));
    expect(posts()).toHaveLength(1);
  });

  it("a double click sends one request, with the total the user saw and one idempotency key", async () => {
    preview();
    reply("POST /api/checkout", { status: 202, body: payment("PENDING") });
    reply(`GET /api/checkout/payments/${PAYMENT}`, { status: 200, body: payment("PENDING") });
    const user = userEvent.setup();
    render(<CheckoutView />);
    const button = await screen.findByRole("button", { name: PAY });

    await user.dblClick(button);

    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(JSON.parse(String(posts()[0].init?.body))).toEqual({ expectedTotalPaise: 13_900 });
    expect(headerOf(posts()[0], "Idempotency-Key")).toMatch(/^[0-9a-f-]{36}$/);
    // Paying: the one button is disabled and says "Paying…"; there is no second way to pay.
    const paying = (await screen.findByRole("button", { name: "Paying…" })) as HTMLButtonElement;
    expect(paying.disabled).toBe(true);
    expect(screen.queryByRole("button", { name: /^Pay ₹/ })).toBeNull();
  });

  it("SUCCEEDED takes the user to the order confirmation and reloads the cart", async () => {
    preview();
    reply("POST /api/checkout", { status: 202, body: payment("PENDING") });
    reply(`GET /api/checkout/payments/${PAYMENT}`, { status: 200, body: payment("SUCCEEDED") });
    const user = userEvent.setup();
    render(<CheckoutView />);

    await user.click(await screen.findByRole("button", { name: PAY }));

    await waitFor(() => expect(router.replace).toHaveBeenCalledWith(`/orders/${PAYMENT}?placed=1`), { timeout: 4000 });
    expect(cart.reload).toHaveBeenCalled();
  });

  it("FAILED keeps the cart, says so, and Try again pays with a NEW key", async () => {
    preview();
    reply("POST /api/checkout", { status: 202, body: payment("PENDING") });
    reply(`GET /api/checkout/payments/${PAYMENT}`, { status: 200, body: payment("FAILED") });
    const user = userEvent.setup();
    render(<CheckoutView />);

    await user.click(await screen.findByRole("button", { name: PAY }));
    expect(await screen.findByText("Payment didn’t go through", {}, { timeout: 4000 })).toBeTruthy();
    expect(screen.getByText(/Nothing was charged\. Your cart is unchanged\./)).toBeTruthy();
    const firstKey = headerOf(posts()[0], "Idempotency-Key");

    await user.click(screen.getByRole("button", { name: "Try again" }));
    reply("POST /api/checkout", { status: 202, body: payment("PENDING") });
    await user.click(await screen.findByRole("button", { name: PAY }));

    await waitFor(() => expect(posts()).toHaveLength(2));
    expect(headerOf(posts()[1], "Idempotency-Key")).not.toBe(firstKey);
  });

  it("UNKNOWN shows 'Confirming your payment…' and never offers a second Pay", async () => {
    preview();
    reply("POST /api/checkout", { status: 202, body: payment("PENDING") });
    reply(`GET /api/checkout/payments/${PAYMENT}`, { status: 200, body: payment("UNKNOWN") });
    const user = userEvent.setup();
    render(<CheckoutView />);

    await user.click(await screen.findByRole("button", { name: PAY }));

    expect(await screen.findAllByText("Confirming your payment…", {}, { timeout: 4000 })).not.toHaveLength(0);
    expect(screen.queryByRole("button", { name: /Pay/ })).toBeNull();
    expect(posts()).toHaveLength(1);
  });

  it("MANUAL_REVIEW shows the same calm 'Confirming your payment…' card and no Pay button", async () => {
    preview();
    reply("POST /api/checkout", { status: 202, body: payment("PENDING") });
    reply(`GET /api/checkout/payments/${PAYMENT}`, { status: 200, body: payment("MANUAL_REVIEW") });
    const user = userEvent.setup();
    render(<CheckoutView />);

    await user.click(await screen.findByRole("button", { name: PAY }));

    expect(await screen.findByText("Confirming your payment…", {}, { timeout: 4000 })).toBeTruthy();
    expect(screen.getByText(/checked by a person/)).toBeTruthy();
    expect(screen.queryByRole("button", { name: /Pay/ })).toBeNull();
  });

  it("an unresolved payment of the assistant opens the page already confirming, with no Pay button", async () => {
    preview({
      code: "payment_in_progress",
      message: "Your previous payment is still being confirmed.",
      payer: "AGENT",
      paymentId: PAYMENT,
      executionState: "UNKNOWN",
    });
    reply(`GET /api/checkout/payments/${PAYMENT}`, { status: 200, body: { ...payment("UNKNOWN"), payer: "AGENT" } });
    render(<CheckoutView />);

    expect(await screen.findByText("Confirming your payment…")).toBeTruthy();
    expect(screen.getByText(/Your previous payment is still being confirmed\./)).toBeTruthy(); // the reason
    expect(screen.queryByRole("button", { name: /Pay/ })).toBeNull();
    expect(posts()).toHaveLength(0);
  });

  it("while Limely Assistant works on the cart, says so, links to it and cannot pay", async () => {
    preview({
      code: "assistant_task_active",
      message: "Limely Assistant is working on your cart.",
      payer: null,
      paymentId: null,
      executionState: null,
    });
    render(<CheckoutView />);

    expect(await screen.findByText("Limely Assistant is working on your cart")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Open Limely Assistant" }).getAttribute("href")).toBe("/assistant");
    // Pay stays in the bar but cannot be used, so nothing can be sent while the assistant works.
    const button = screen.getByRole("button", { name: PAY }) as HTMLButtonElement;
    expect(button.disabled).toBe(true);
    await userEvent.setup().click(button);
    expect(posts()).toHaveLength(0);
  });

  it("a refresh while paying goes straight back to following that payment, with the same key", async () => {
    window.sessionStorage.setItem("limely.checkout.key", "key-from-before-the-refresh");
    window.sessionStorage.setItem("limely.checkout.payment", PAYMENT);
    preview();
    reply(`GET /api/checkout/payments/${PAYMENT}`, { status: 200, body: payment("PENDING") });
    render(<CheckoutView />);

    expect(((await screen.findByRole("button", { name: "Paying…" })) as HTMLButtonElement).disabled).toBe(true);
    expect(posts()).toHaveLength(0);
  });
});
