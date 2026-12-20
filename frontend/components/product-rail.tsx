"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { useAuth } from "@/components/auth/auth-provider";
import { ProductCard } from "@/components/product-card";
import type { ProductListDto } from "@/lib/api";
import { fetchBestPrices, fetchOrderAgain } from "@/lib/shelf";

const DEFAULT_TITLE = "Repeat & save";

const TABS = [
  { id: "trending", label: "Trending now" },
  { id: "best-prices", label: "Best prices" },
  { id: "order-again", label: "Order again" },
] as const;

type TabId = (typeof TABS)[number]["id"];
/** Tabs whose products are fetched in the browser, once, on first click. */
type RemoteTab = Exclude<TabId, "trending">;

type Slot =
  | { state: "idle" }
  | { state: "loading" }
  | { state: "ready"; products: ProductListDto[] }
  | { state: "error"; message: string };

const IDLE: Slot = { state: "idle" };
const LOADING: Slot = { state: "loading" };

const FETCHERS: Record<
  RemoteTab,
  (signal: AbortSignal) => Promise<ProductListDto[]>
> = {
  "best-prices": fetchBestPrices,
  "order-again": fetchOrderAgain,
};

const EMPTY_TEXT: Record<TabId, string> = {
  trending: "No products to show yet.",
  "best-prices": "No deals right now. Check back soon.",
  "order-again": "No past orders yet.",
};

function errorMessage(error: unknown): string {
  return error instanceof Error && error.message
    ? error.message
    : "Couldn’t load these products. Please try again.";
}

export function ProductRail({
  products,
  title = DEFAULT_TITLE,
}: {
  /** Trending now: the popular products the server already fetched. No extra call. */
  products: ProductListDto[];
  title?: string;
}) {
  const { status, user } = useAuth();
  const userId = user?.id ?? null;
  const signedIn = status === "signedIn";

  const [selected, setSelected] = useState<TabId>("trending");
  const [slots, setSlots] = useState<Record<RemoteTab, Slot>>({
    "best-prices": IDLE,
    "order-again": IDLE,
  });
  const [slotsOwner, setSlotsOwner] = useState<number | null>(userId);
  // The request each remote tab is waiting for. A response only counts while it is still the one here.
  const inFlight = useRef<Record<RemoteTab, AbortController | null>>({
    "best-prices": null,
    "order-again": null,
  });

  // One shopper's purchases must never show for another: a different user starts Order again afresh.
  if (slotsOwner !== userId) {
    setSlotsOwner(userId);
    setSlots((previous) => ({ ...previous, "order-again": IDLE }));
    setSelected((current) => (current === "order-again" ? "trending" : current));
  }

  useEffect(() => {
    const requests = inFlight.current;
    return () => {
      requests["order-again"]?.abort();
      requests["order-again"] = null;
    };
  }, [userId]);

  useEffect(() => {
    const requests = inFlight.current;
    return () => {
      for (const tab of Object.keys(requests) as RemoteTab[]) {
        requests[tab]?.abort();
        requests[tab] = null;
      }
    };
  }, []);

  const showTabs = title === DEFAULT_TITLE;
  const visibleTabs = TABS.filter(
    (tab) => tab.id !== "order-again" || signedIn,
  );
  const active: TabId =
    showTabs && visibleTabs.some((tab) => tab.id === selected)
      ? selected
      : "trending";

  const load = useCallback((tab: RemoteTab) => {
    const requests = inFlight.current;
    requests[tab]?.abort();
    const controller = new AbortController();
    requests[tab] = controller;
    setSlots((previous) => ({ ...previous, [tab]: LOADING }));

    FETCHERS[tab](controller.signal).then(
      (list) => {
        if (requests[tab] !== controller) return; // abandoned or replaced: ignore
        requests[tab] = null;
        setSlots((previous) => ({
          ...previous,
          [tab]: { state: "ready", products: list },
        }));
      },
      (error: unknown) => {
        if (requests[tab] !== controller) return;
        requests[tab] = null;
        setSlots((previous) => ({
          ...previous,
          [tab]: { state: "error", message: errorMessage(error) },
        }));
      },
    );
  }, []);

  function select(tab: TabId) {
    if (tab === active) return;
    // Leaving a tab that is still loading abandons that request: a late answer is ignored,
    // and coming back starts it again.
    if (active !== "trending" && slots[active].state === "loading") {
      inFlight.current[active]?.abort();
      inFlight.current[active] = null;
      setSlots((previous) => ({ ...previous, [active]: IDLE }));
    }
    setSelected(tab);
    // Fetched once: only a tab that has never loaded starts a request. Errors wait for "Try again".
    if (tab !== "trending" && slots[tab].state === "idle") load(tab);
  }

  const slot: Slot =
    active === "trending"
      ? { state: "ready", products }
      : slots[active];

  return (
    <section aria-labelledby="product-rail-title">
      <div className="flex items-end justify-between gap-3">
        <div>
          <p className="text-xs font-semibold uppercase tracking-[0.13em] text-muted">
            Your picks
          </p>
          <h2
            id="product-rail-title"
            className="mt-1 font-heading text-xl font-bold tracking-tight text-ink"
          >
            {title}
          </h2>
        </div>
        <a
          href="#products"
          className="min-h-11 inline-flex items-center text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
        >
          See all
        </a>
      </div>

      {showTabs && (
        <div
          className="relative mt-3 flex gap-2 overflow-x-auto pb-1"
          role="tablist"
          aria-label="Product suggestions"
        >
          {visibleTabs.map((tab) => (
            <button
              key={tab.id}
              id={`product-tab-${tab.id}`}
              type="button"
              role="tab"
              aria-selected={active === tab.id}
              aria-controls="products"
              onClick={() => select(tab.id)}
              className={`min-h-11 shrink-0 rounded-full border px-4 text-sm font-semibold focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink ${
                active === tab.id
                  ? "border-ink bg-ink text-white"
                  : "border-line bg-white text-muted"
              }`}
            >
              {tab.label}
            </button>
          ))}
        </div>
      )}

      <div
        id="products"
        role={showTabs ? "tabpanel" : undefined}
        aria-labelledby={showTabs ? `product-tab-${active}` : undefined}
        aria-label={showTabs ? undefined : "Product suggestions"}
        aria-busy={slot.state === "loading" || slot.state === "idle"}
        className="mt-4"
      >
        {slot.state === "ready" ? (
          slot.products.length ? (
            <div className="relative flex gap-3 overflow-x-auto pb-2 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
              {slot.products.map((product) => (
                <ProductCard key={product.id} product={product} />
              ))}
            </div>
          ) : (
            <p className="w-full rounded-2xl border border-line bg-white p-5 text-sm text-muted">
              {EMPTY_TEXT[active]}
            </p>
          )
        ) : slot.state === "error" ? (
          <div
            role="alert"
            className="flex flex-col items-start gap-3 rounded-2xl border border-line bg-white p-5"
          >
            <p className="text-sm text-muted">{slot.message}</p>
            <button
              type="button"
              onClick={() => active !== "trending" && load(active)}
              className="min-h-11 rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
            >
              Try again
            </button>
          </div>
        ) : (
          <div role="status" className="relative flex gap-3 overflow-hidden pb-2">
            <span className="sr-only">Loading products…</span>
            {[0, 1, 2].map((index) => (
              <div
                key={index}
                aria-hidden="true"
                className="h-[236px] w-[148px] shrink-0 animate-pulse rounded-2xl border border-line bg-white"
              />
            ))}
          </div>
        )}
      </div>
    </section>
  );
}
