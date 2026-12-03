"use client";

import Link from "next/link";
import { useParams, useSearchParams } from "next/navigation";
import { useEffect, useState } from "react";
import { ArrowLeft, Check } from "lucide-react";
import { PayerBadge } from "@/components/orders/payer-badge";
import { StoreNavigation } from "@/components/store-navigation";
import { formatPaise } from "@/lib/api";
import { getOrder, type OrderDetail } from "@/lib/orders";
import { LEDGER_LABELS } from "@/lib/trust";

const timeFormat = new Intl.DateTimeFormat("en-IN", {
  day: "numeric",
  month: "short",
  year: "numeric",
  hour: "numeric",
  minute: "2-digit",
  second: "2-digit",
  timeZone: "Asia/Kolkata",
});

type State = { status: "loading" } | { status: "error"; message: string } | { status: "ready"; order: OrderDetail };

export function OrderDetailView() {
  const id = String(useParams<{ id: string }>().id ?? "");
  const placed = useSearchParams().get("placed") === "1";
  const [state, setState] = useState<State>({ status: "loading" });

  useEffect(() => {
    let current = true;
    // eslint-disable-next-line react-hooks/set-state-in-effect -- start the load for this order
    setState({ status: "loading" });
    getOrder(id)
      .then((order) => {
        if (current) setState({ status: "ready", order });
      })
      .catch((error: unknown) => {
        if (current) {
          setState({ status: "error", message: error instanceof Error ? error.message : "We couldn’t load this order." });
        }
      });
    return () => {
      current = false;
    };
  }, [id]);

  return (
    <main className="mx-auto flex min-h-screen w-full max-w-md flex-col gap-4 px-5 pb-28 pt-6">
      <Link
        href="/orders"
        className="inline-flex min-h-11 items-center gap-2 text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
      >
        <ArrowLeft size={17} aria-hidden="true" /> All orders
      </Link>

      {state.status === "loading" && (
        <div aria-label="Loading order" className="animate-pulse space-y-3">
          <div className="h-24 rounded-2xl bg-line" />
          <div className="h-40 rounded-2xl bg-line" />
        </div>
      )}
      {state.status === "error" && (
        <p role="alert" className="rounded-2xl border border-line bg-white p-4 text-sm text-ink">
          {state.message}
        </p>
      )}
      {state.status === "ready" && <Order order={state.order} placed={placed} />}
      <StoreNavigation />
    </main>
  );
}

function Order({ order, placed }: { order: OrderDetail; placed: boolean }) {
  return (
    <>
      {placed && (
        <section role="status" className="rounded-[28px] bg-lime-tint p-5 text-ink">
          <p className="flex items-center gap-2 font-heading text-xl font-bold">
            <Check size={20} className="text-success" aria-hidden="true" /> Order placed
          </p>
          <p className="mt-1 text-sm">This was a demo payment: no real money moved.</p>
        </section>
      )}

      <header className="rounded-[28px] border border-line bg-white p-5">
        <div className="flex items-start justify-between gap-3">
          <div>
            <h1 className="font-heading text-2xl font-bold tracking-tight text-ink">Order</h1>
            <p className="mt-0.5 break-all text-xs text-muted">{order.id}</p>
          </div>
          <PayerBadge payer={order.payer} label={order.payerLabel} />
        </div>
        <dl className="mt-4 grid grid-cols-2 gap-3 text-sm">
          <div>
            <dt className="text-xs text-muted">Status</dt>
            <dd className="font-bold text-ink">Paid</dd>
          </div>
          <div>
            <dt className="text-xs text-muted">Paid by</dt>
            <dd className="font-bold text-ink">{order.payerLabel}</dd>
          </div>
          <div className="col-span-2">
            <dt className="text-xs text-muted">Time</dt>
            <dd className="font-bold text-ink">{timeFormat.format(new Date(order.paidAt))}</dd>
          </div>
        </dl>
      </header>

      <section aria-labelledby="order-items" className="rounded-2xl border border-line bg-white">
        <h2 id="order-items" className="px-4 pt-4 font-heading text-base font-bold text-ink">
          Items
        </h2>
        <ul className="divide-y divide-line">
          {order.lines.map((line) => (
            <li key={line.slug} className="flex items-center gap-3 p-4">
              <div className="min-w-0 flex-1">
                <p className="text-sm font-semibold text-ink">{line.name}</p>
                <p className="text-xs text-muted">
                  {line.quantity} × {formatPaise(line.unitPricePaise)}
                </p>
              </div>
              <p className="text-sm font-bold text-ink">{formatPaise(line.lineTotalPaise)}</p>
            </li>
          ))}
        </ul>
      </section>

      <section aria-labelledby="order-bill" className="rounded-2xl border border-line bg-white p-4">
        <h2 id="order-bill" className="font-heading text-base font-bold text-ink">
          Amounts
        </h2>
        <dl className="mt-3 space-y-2.5 text-sm">
          <Row label="Item total">{formatPaise(order.itemTotalPaise)}</Row>
          <Row label="Delivery fee">
            {order.deliveryFeePaise === 0 ? (
              <span className="font-bold text-success">FREE</span>
            ) : (
              formatPaise(order.deliveryFeePaise)
            )}
          </Row>
          <Row label="Handling fee">{formatPaise(order.handlingFeePaise)}</Row>
          <div className="flex items-center justify-between border-t border-line pt-3 text-base font-bold text-ink">
            <dt>Total paid</dt>
            <dd>{formatPaise(order.totalPaise)}</dd>
          </div>
        </dl>
      </section>

      <section aria-labelledby="order-ledger" className="rounded-2xl border border-line bg-white p-4">
        <h2 id="order-ledger" className="font-heading text-base font-bold text-ink">
          Ledger entries
        </h2>
        <p className="mt-1 text-xs text-muted">The tamper-evident record of this payment.</p>
        <ol className="mt-3 space-y-3">
          {order.ledger.map((entry) => (
            <li key={entry.seq} className="text-sm">
              <p className="font-semibold text-ink">{LEDGER_LABELS[entry.type] ?? entry.type}</p>
              <p className="text-xs text-muted">
                #{entry.seq} · {timeFormat.format(new Date(entry.createdAt))} · {entry.hash.slice(0, 10)}…
              </p>
            </li>
          ))}
        </ol>
      </section>
    </>
  );
}

function Row({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div className="flex items-center justify-between text-ink">
      <dt className="text-muted">{label}</dt>
      <dd>{children}</dd>
    </div>
  );
}
