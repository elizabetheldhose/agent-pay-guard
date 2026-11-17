// @vitest-environment jsdom
import { act, cleanup, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ProductRail } from "@/components/product-rail";
import type { ProductListDto } from "@/lib/api";

// The rail is the unit under test: auth and the product card are stand-ins.
const auth = vi.hoisted(() => ({
  value: { status: "signedIn", user: { id: 1 } } as {
    status: string;
    user: { id: number } | null;
  },
}));
vi.mock("@/components/auth/auth-provider", () => ({
  useAuth: () => auth.value,
}));
vi.mock("@/components/product-card", async () => {
  const { createElement } = await import("react");
  return {
    ProductCard: ({ product }: { product: ProductListDto }) =>
      createElement("div", { "data-testid": "card" }, product.name),
  };
});

function product(id: number, name: string): ProductListDto {
  return {
    id,
    slug: name.toLowerCase(),
    name,
    categorySlug: "fruits",
    categoryName: "Fruits",
    unitLabel: "1 kg",
    pricePaise: 1000,
    mrpPaise: 1500,
    imageUrl: null,
    stockQty: 5,
    rating: 4.5,
    ratingCount: 10,
  };
}

const TRENDING = [product(1, "Mango"), product(2, "Guava")];
const DEALS = [product(3, "Papaya"), product(4, "Lychee")];
const BOUGHT = [product(5, "Banana")];

/** One request the component made; the test decides when and how it is answered. */
interface Call {
  url: string;
  signal: AbortSignal;
  respond: (body: unknown) => Promise<void>;
  fail: (status: number, detail: string) => Promise<void>;
}

let calls: Call[];

beforeEach(() => {
  calls = [];
  auth.value = { status: "signedIn", user: { id: 1 } };
  vi.stubGlobal(
    "fetch",
    vi.fn(
      (url: string, init: RequestInit) =>
        new Promise((resolve, reject) => {
          const signal = init.signal as AbortSignal;
          signal.addEventListener("abort", () =>
            reject(new DOMException("Aborted", "AbortError")),
          );
          calls.push({
            url,
            signal,
            respond: (body) =>
              act(async () => {
                resolve({ ok: true, status: 200, json: async () => body });
              }),
            fail: (status, detail) =>
              act(async () => {
                resolve({
                  ok: false,
                  status,
                  json: async () => ({ detail }),
                });
              }),
          });
        }),
    ),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const bestPricesPage = (items: ProductListDto[]) => ({ content: items });
const callsTo = (fragment: string) =>
  calls.filter((call) => call.url.includes(fragment));
const shown = () =>
  screen.queryAllByTestId("card").map((card) => card.textContent);
const tab = (name: string) => screen.getByRole("tab", { name });

describe("ProductRail tabs", () => {
  it("shows Trending now first, from the props, without any request", () => {
    render(<ProductRail products={TRENDING} />);

    expect(tab("Trending now").getAttribute("aria-selected")).toBe("true");
    expect(shown()).toEqual(["Mango", "Guava"]);
    expect(calls).toHaveLength(0);
  });

  it("fetches Best prices once, on first click, and serves it from the cache after that", async () => {
    const user = userEvent.setup();
    render(<ProductRail products={TRENDING} />);

    await user.click(tab("Best prices"));
    expect(callsTo("/api/products?sort=discount")).toHaveLength(1);
    expect(screen.getByRole("status").textContent).toContain("Loading");

    await callsTo("sort=discount")[0].respond(bestPricesPage(DEALS));
    expect(shown()).toEqual(["Papaya", "Lychee"]);

    await user.click(tab("Trending now"));
    expect(shown()).toEqual(["Mango", "Guava"]);
    await user.click(tab("Best prices"));
    expect(shown()).toEqual(["Papaya", "Lychee"]);
    expect(calls).toHaveLength(1);
  });

  it("fetches Order again once and keeps it for the next visit", async () => {
    const user = userEvent.setup();
    render(<ProductRail products={TRENDING} />);

    await user.click(tab("Order again"));
    await callsTo("/api/me/reorder")[0].respond(BOUGHT);
    expect(shown()).toEqual(["Banana"]);

    await user.click(tab("Trending now"));
    await user.click(tab("Order again"));

    expect(shown()).toEqual(["Banana"]);
    expect(callsTo("/api/me/reorder")).toHaveLength(1);
  });

  it("hides Order again for guests, and until sign-in is known", () => {
    auth.value = { status: "guest", user: null };
    const { rerender } = render(<ProductRail products={TRENDING} />);
    expect(screen.queryByRole("tab", { name: "Order again" })).toBeNull();
    expect(screen.getAllByRole("tab").map((t) => t.textContent)).toEqual([
      "Trending now",
      "Best prices",
    ]);

    auth.value = { status: "loading", user: null };
    rerender(<ProductRail products={TRENDING} />);
    expect(screen.queryByRole("tab", { name: "Order again" })).toBeNull();

    auth.value = { status: "signedIn", user: { id: 1 } };
    rerender(<ProductRail products={TRENDING} />);
    expect(screen.getByRole("tab", { name: "Order again" })).toBeTruthy();
  });

  it("says so when there are no past orders", async () => {
    const user = userEvent.setup();
    render(<ProductRail products={TRENDING} />);

    await user.click(tab("Order again"));
    await callsTo("/api/me/reorder")[0].respond([]);

    expect(screen.getByText("No past orders yet.")).toBeTruthy();
    expect(shown()).toEqual([]);
  });

  it("shows an error with a retry, and retrying loads the products", async () => {
    const user = userEvent.setup();
    render(<ProductRail products={TRENDING} />);

    await user.click(tab("Best prices"));
    await callsTo("sort=discount")[0].fail(500, "The shop is having a moment.");

    expect(screen.getByRole("alert").textContent).toContain(
      "The shop is having a moment.",
    );
    // Coming back to an errored tab does not retry on its own.
    await user.click(tab("Trending now"));
    await user.click(tab("Best prices"));
    expect(callsTo("sort=discount")).toHaveLength(1);

    await user.click(screen.getByRole("button", { name: "Try again" }));
    expect(callsTo("sort=discount")).toHaveLength(2);
    await callsTo("sort=discount")[1].respond(bestPricesPage(DEALS));

    expect(screen.queryByRole("alert")).toBeNull();
    expect(shown()).toEqual(["Papaya", "Lychee"]);
  });

  it("ignores a late answer for a tab the user has already left", async () => {
    const user = userEvent.setup();
    render(<ProductRail products={TRENDING} />);

    await user.click(tab("Best prices"));
    const slow = callsTo("sort=discount")[0];
    await user.click(tab("Order again"));
    await callsTo("/api/me/reorder")[0].respond(BOUGHT);

    expect(slow.signal.aborted).toBe(true);
    // The abandoned request cannot answer any more, and nothing from it reaches the screen.
    await slow.respond(bestPricesPage(DEALS));
    expect(shown()).toEqual(["Banana"]);

    // Returning to the abandoned tab starts it afresh.
    await user.click(tab("Best prices"));
    expect(callsTo("sort=discount")).toHaveLength(2);
    await callsTo("sort=discount")[1].respond(bestPricesPage(DEALS));
    expect(shown()).toEqual(["Papaya", "Lychee"]);
  });

  it("never shows one shopper's past orders to the next", async () => {
    const user = userEvent.setup();
    const { rerender } = render(<ProductRail products={TRENDING} />);
    await user.click(tab("Order again"));
    await callsTo("/api/me/reorder")[0].respond(BOUGHT);
    expect(shown()).toEqual(["Banana"]);

    auth.value = { status: "signedIn", user: { id: 2 } };
    rerender(<ProductRail products={TRENDING} />);

    // The old list is gone and the rail is back on Trending now.
    expect(shown()).toEqual(["Mango", "Guava"]);
    await user.click(tab("Order again"));
    expect(callsTo("/api/me/reorder")).toHaveLength(2);
  });

  it("falls back to Trending now when the shopper signs out on Order again", async () => {
    const user = userEvent.setup();
    const { rerender } = render(<ProductRail products={TRENDING} />);
    await user.click(tab("Order again"));
    await callsTo("/api/me/reorder")[0].respond(BOUGHT);

    auth.value = { status: "guest", user: null };
    rerender(<ProductRail products={TRENDING} />);

    expect(screen.queryByRole("tab", { name: "Order again" })).toBeNull();
    expect(tab("Trending now").getAttribute("aria-selected")).toBe("true");
    expect(shown()).toEqual(["Mango", "Guava"]);
  });

  it("shows no tabs for a custom title", () => {
    render(<ProductRail products={TRENDING} title="Fruits" />);

    expect(screen.queryAllByRole("tab")).toHaveLength(0);
    expect(shown()).toEqual(["Mango", "Guava"]);
  });
});
