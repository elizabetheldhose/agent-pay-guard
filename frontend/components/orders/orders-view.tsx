"use client";

import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import { ArrowLeft, Check, ChevronRight, ReceiptText } from "lucide-react";
import { useDemo } from "@/components/demo/demo-provider";
import { PayerBadge } from "@/components/orders/payer-badge";
import { EARLIER_ORDER_LABEL } from "@/lib/demo";
import { StoreNavigation } from "@/components/store-navigation";
import { ThumbStrip } from "@/components/ui/thumb-strip";
import { formatPaise } from "@/lib/api";
import {
  listOrders,
  ORDER_FILTERS,
  ordersHref,
  parseOrderFilter,
  productImageForSlug,
  type OrderFilter,
  type OrderSummary,
} from "@/lib/orders";
import { pluralize } from "@/lib/plural";

const dateFormat = new Intl.DateTimeFormat("en-IN", {
  day: "numeric",
  month: "short",
  year: "numeric",
  hour: "numeric",
  minute: "2-digit",
  timeZone: "Asia/Kolkata",
});

type State =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "ready"; orders: OrderSummary[]; next: string | null; more: "idle" | "loading" | "error" };

export function OrdersView() {
  const router = useRouter();
  const filter = parseOrderFilter(useSearchParams().get("payer"));
  const demo = useDemo()?.demo === true;
  const [state, setState] = useState<State>({ status: "loading" });

  // Each filter is its own list. A late answer for a filter you have already left is dropped.
  useEffect(() => {
    let current = true;
    // eslint-disable-next-line react-hooks/set-state-in-effect -- start the load for the chosen filter
    setState({ status: "loading" });
    listOrders(filter)
      .then((page) => {
        if (current) setState({ status: "ready", orders: page.orders, next: page.nextBefore, more: "idle" });
      })
      .catch((error: unknown) => {
        if (current) {
          setState({ status: "error", message: error instanceof Error ? error.message : "We couldn’t load your orders." });
        }
      });
    return () => {
      current = false;
    };
  }, [filter]);

  const loadMore = useCallback(async () => {
    if (state.status !== "ready" || !state.next || state.more === "loading") return;
    const { orders, next } = state;
    setState({ status: "ready", orders, next, more: "loading" });
    try {
      const page = await listOrders(filter, next);
      setState((now) =>
        now.status === "ready"
          ? { status: "ready", orders: [...now.orders, ...page.orders], next: page.nextBefore, more: "idle" }
          : now,
      );
    } catch {
      setState((now) => (now.status === "ready" ? { ...now, more: "error" } : now));
    }
  }, [state, filter]);

  return (
    <main className="mx-auto flex min-h-screen w-full max-w-md flex-col gap-4 px-5 pb-[calc(8rem+env(safe-area-inset-bottom))] pt-6">
      <Link
        href="/"
        className="inline-flex min-h-11 items-center gap-2 text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
      >
        <ArrowLeft size={17} aria-hidden="true" /> Back to shop
      </Link>
      <h1 className="font-heading text-3xl font-bold tracking-tight text-ink">Your orders</h1>

      <div role="group" aria-label="Filter orders" className="flex gap-2">
        {ORDER_FILTERS.map((option) => (
          <FilterChip
            key={option.value}
            option={option}
            selected={option.value === filter}
            onSelect={() => router.replace(ordersHref(option.value))}
          />
        ))}
      </div>

      {state.status === "loading" && (
        <div aria-label="Loading orders" className="animate-pulse space-y-3">
          <div className="h-24 rounded-2xl bg-line" />
          <div className="h-24 rounded-2xl bg-line" />
        </div>
      )}
      {state.status === "error" && (
        <p role="alert" className="rounded-2xl border border-line bg-white p-4 text-sm text-ink">
          {state.message}
        </p>
      )}
      {state.status === "ready" && state.orders.length === 0 && <Empty filter={filter} />}
      {state.status === "ready" && state.orders.length > 0 && (
        <>
          <ul className="space-y-3" aria-live="polite">
            {state.orders.map((order, index) => (
              <li key={order.id}>
                {/* In the demo the seeded order is the account's oldest: the last row of the final page. */}
                <OrderCard order={order} earlier={demo && !state.next && index === state.orders.length - 1 && order.payer === "AGENT"} />
              </li>
            ))}
          </ul>
          {state.next && (
            <div className="flex flex-col items-center gap-2">
              {state.more === "error" && (
                <p role="alert" className="text-sm text-muted">
                  We couldn’t load more orders.
                </p>
              )}
              <button
                type="button"
                onClick={loadMore}
                disabled={state.more === "loading"}
                className="inline-flex min-h-11 items-center rounded-full border border-line bg-white px-5 text-sm font-semibold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:text-muted"
              >
                {state.more === "loading" ? "Loading…" : "Load more"}
              </button>
            </div>
          )}
        </>
      )}
      <StoreNavigation />
    </main>
  );
}

function FilterChip({
  option,
  selected,
  onSelect,
}: {
  option: { value: OrderFilter; label: string };
  selected: boolean;
  onSelect: () => void;
}) {
  return (
    <button
      type="button"
      aria-pressed={selected}
      onClick={onSelect}
      className={`inline-flex min-h-11 items-center gap-1.5 rounded-full border px-5 text-sm font-semibold focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink ${
        selected ? "border-lime bg-lime text-ink" : "border-line bg-white text-ink"
      }`}
    >
      {selected && <Check size={15} aria-hidden="true" />}
      {option.label}
    </button>
  );
}

const CARD_THUMBS = 3;

function OrderCard({ order, earlier }: { order: OrderSummary; earlier: boolean }) {
  const slugs = order.previewSlugs ?? [];
  return (
    <Link
      href={`/orders/${order.id}`}
      className="block rounded-[28px] border border-line bg-white p-4 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
    >
      <div className="flex items-start justify-between gap-3">
        <p className="text-xs text-muted">
          {dateFormat.format(new Date(order.paidAt))}
          {earlier && <span className="ml-2 font-semibold text-ink">{EARLIER_ORDER_LABEL}</span>}
        </p>
        <span className="inline-flex items-center gap-1 text-xs font-bold text-success">
          <Check size={13} aria-hidden="true" /> Paid
        </span>
      </div>
      {slugs.length > 0 && (
        <div className="mt-3">
          <ThumbStrip
            thumbs={slugs.map((slug) => ({ key: slug, src: productImageForSlug(slug), name: slug }))}
            total={order.itemCount}
            max={CARD_THUMBS}
            size={44}
          />
        </div>
      )}
      <div className="mt-3 flex items-end justify-between gap-3">
        <div>
          <p className="font-heading text-xl font-bold tabular-nums text-ink">{formatPaise(order.totalPaise)}</p>
          <p className="text-sm text-muted">
            {pluralize(order.itemCount, "item")}
          </p>
        </div>
        <div className="flex items-center gap-2">
          <PayerBadge payer={order.payer} label={order.payerLabel} />
          <ChevronRight size={18} className="shrink-0 text-muted" aria-hidden="true" />
        </div>
      </div>
    </Link>
  );
}

function Empty({ filter }: { filter: OrderFilter }) {
  const copy =
    filter === "agents"
      ? {
          text: "No assistant orders yet. Ask the assistant to restock your groceries.",
          href: "/assistant",
          action: "Ask Limely Assistant",
        }
      : filter === "me"
        ? { text: "You haven’t paid for an order yourself yet.", href: "/", action: "Start shopping" }
        : { text: "Orders you or Limely Assistant pay for will show up here.", href: "/", action: "Start shopping" };
  return (
    <section className="mt-4 flex flex-col items-center rounded-[28px] border border-line bg-white px-6 py-10 text-center">
      <span className="flex size-16 items-center justify-center rounded-[22px] bg-lime-tint text-success">
        <ReceiptText size={30} aria-hidden="true" />
      </span>
      <h2 className="mt-4 font-heading text-xl font-bold text-ink">No orders yet</h2>
      <p className="mt-1 text-sm text-muted">{copy.text}</p>
      <Link
        href={copy.href}
        className="mt-5 inline-flex min-h-11 items-center rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
      >
        {copy.action}
      </Link>
    </section>
  );
}
