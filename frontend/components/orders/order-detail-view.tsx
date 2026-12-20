"use client";

import Link from "next/link";
import { useParams, useSearchParams } from "next/navigation";
import { useEffect, useState } from "react";
import { ArrowLeft, BadgeCheck, Check, ShieldAlert } from "lucide-react";
import { BillRow } from "@/components/cart/bill-row";
import { PayerBadge } from "@/components/orders/payer-badge";
import { StoreNavigation } from "@/components/store-navigation";
import { ProductImage } from "@/components/product-image";
import { formatPaise } from "@/lib/api";
import { DEMO_ADDRESS } from "@/lib/checkout";
import { getOrder, productImageForSlug, type OrderDetail } from "@/lib/orders";
import { ledgerLabel, verifyLedger, type LedgerVerification } from "@/lib/trust";

const dateTimeFormat = new Intl.DateTimeFormat("en-IN", {
  day: "numeric",
  month: "short",
  year: "numeric",
  hour: "numeric",
  minute: "2-digit",
  timeZone: "Asia/Kolkata",
});

const stepTimeFormat = new Intl.DateTimeFormat("en-IN", {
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
    <main className="mx-auto flex min-h-screen w-full max-w-md flex-col gap-4 px-5 pb-[calc(8rem+env(safe-area-inset-bottom))] pt-6">
      {!placed && (
        <Link
          href="/orders"
          className="inline-flex min-h-11 items-center gap-2 text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
        >
          <ArrowLeft size={17} aria-hidden="true" /> All orders
        </Link>
      )}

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
      {state.status === "ready" && (placed ? <Confirmation order={state.order} /> : <Order order={state.order} />)}
      <StoreNavigation />
    </main>
  );
}

/** /orders/{id}?placed=1: the screen after paying. Details are one button away. */
function Confirmation({ order }: { order: OrderDetail }) {
  return (
    <section
      role="status"
      className="mt-8 flex flex-col items-center rounded-[28px] border border-line bg-white px-6 py-10 text-center"
    >
      <span className="flex size-24 items-center justify-center rounded-full bg-success text-white">
        <Check size={52} strokeWidth={3} aria-hidden="true" />
      </span>
      <h1 className="mt-5 font-heading text-3xl font-bold tracking-tight text-ink">Order placed</h1>
      <p className="mt-2 font-heading text-2xl font-bold tabular-nums text-ink">
        <span className="sr-only">Amount paid: </span>
        {formatPaise(order.totalPaise)}
      </p>
      <p className="mt-0.5 text-sm text-muted">paid</p>
      <p className="mt-4 rounded-full bg-lime-tint px-4 py-1.5 text-sm font-bold text-ink">
        Arriving in {DEMO_ADDRESS.eta}
      </p>
      <p className="mt-3 text-xs text-muted">This was a demo payment: no real money moved.</p>
      <div className="mt-7 flex w-full flex-col gap-3">
        <Link
          href={`/orders/${encodeURIComponent(order.id)}`}
          replace
          className="flex min-h-12 items-center justify-center rounded-full bg-lime px-5 text-sm font-bold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        >
          View order details
        </Link>
        <Link
          href="/"
          className="flex min-h-12 items-center justify-center rounded-full border border-line bg-white px-5 text-sm font-bold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        >
          Back to shop
        </Link>
      </div>
    </section>
  );
}

function Order({ order }: { order: OrderDetail }) {
  return (
    <>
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
            <dd className="flex items-center gap-1 font-bold text-success">
              <Check size={15} aria-hidden="true" /> Paid
            </dd>
          </div>
          <div>
            <dt className="text-xs text-muted">Paid by</dt>
            <dd className="font-bold text-ink">{order.payerLabel}</dd>
          </div>
          <div className="col-span-2">
            <dt className="text-xs text-muted">Time</dt>
            <dd className="font-bold text-ink">{dateTimeFormat.format(new Date(order.paidAt))}</dd>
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
              <span className="relative size-12 shrink-0 overflow-hidden rounded-xl border border-line bg-white">
                <ProductImage src={productImageForSlug(line.slug)} alt="" sizes="48px" iconSize={16} />
              </span>
              <div className="min-w-0 flex-1">
                <p className="text-sm font-semibold text-ink">{line.name}</p>
                <p className="text-xs text-muted">
                  Qty {line.quantity} × {formatPaise(line.unitPricePaise)}
                </p>
              </div>
              <p className="text-sm font-bold text-ink">{formatPaise(line.lineTotalPaise)}</p>
            </li>
          ))}
        </ul>
      </section>

      <section aria-labelledby="order-bill" className="rounded-2xl border border-line bg-white p-4">
        <h2 id="order-bill" className="font-heading text-base font-bold text-ink">
          Bill details
        </h2>
        <dl className="mt-3 space-y-2.5 text-sm">
          <BillRow label="Item total">{formatPaise(order.itemTotalPaise)}</BillRow>
          <BillRow label="Delivery fee">
            {order.deliveryFeePaise === 0 ? (
              <span className="font-bold text-success">FREE</span>
            ) : (
              formatPaise(order.deliveryFeePaise)
            )}
          </BillRow>
          <BillRow label="Handling fee">{formatPaise(order.handlingFeePaise)}</BillRow>
          <div className="flex items-center justify-between border-t border-line pt-3 text-base font-bold text-ink">
            <dt>Total paid</dt>
            <dd>{formatPaise(order.totalPaise)}</dd>
          </div>
        </dl>
      </section>

      <AuditTrail order={order} />
    </>
  );
}

type Chain = { status: "checking" } | { status: "unavailable" } | { status: "done"; result: LedgerVerification };

function AuditTrail({ order }: { order: OrderDetail }) {
  const [chain, setChain] = useState<Chain>({ status: "checking" });

  useEffect(() => {
    let current = true;
    verifyLedger()
      .then((result) => {
        if (current) setChain({ status: "done", result });
      })
      .catch(() => {
        if (current) setChain({ status: "unavailable" });
      });
    return () => {
      current = false;
    };
  }, [order.id]);

  return (
    <section aria-labelledby="order-audit" className="rounded-2xl border border-line bg-white p-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 id="order-audit" className="font-heading text-base font-bold text-ink">
          Audit trail
        </h2>
        {chain.status === "done" && chain.result.valid && (
          <span className="inline-flex items-center gap-1.5 rounded-full bg-lime-tint px-3 py-1 text-xs font-bold text-success">
            <BadgeCheck size={14} aria-hidden="true" /> Chain verified
          </span>
        )}
        {chain.status === "done" && !chain.result.valid && (
          <span
            role="alert"
            className="inline-flex items-center gap-1.5 rounded-full bg-red-50 px-3 py-1 text-xs font-bold text-red-800"
          >
            <ShieldAlert size={14} aria-hidden="true" /> Chain broken at #{chain.result.firstBrokenSeq}
          </span>
        )}
        {chain.status === "unavailable" && <span className="text-xs text-muted">Chain check unavailable</span>}
      </div>
      <p className="mt-1 text-xs text-muted">The tamper-evident record of this payment, in order.</p>
      <ol className="mt-3 space-y-3 border-l-2 border-line pl-4">
        {order.ledger.map((entry) => (
          <li key={entry.seq} className="text-sm">
            <p className="font-semibold text-ink">{ledgerLabel(entry.type)}</p>
            <p className="text-xs text-muted">
              <time dateTime={entry.createdAt}>{stepTimeFormat.format(new Date(entry.createdAt))}</time> · #{entry.seq} ·{" "}
              <span title="Start of this entry’s hash" className="font-mono">
                {entry.hash.slice(0, 8)}
              </span>
            </p>
          </li>
        ))}
      </ol>
    </section>
  );
}
