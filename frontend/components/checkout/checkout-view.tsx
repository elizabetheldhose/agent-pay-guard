"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import { ArrowLeft, Bot, Check, ChevronDown, Clock, Loader2, ShieldAlert, ShoppingBasket, TriangleAlert, X } from "lucide-react";
import { BillRow } from "@/components/cart/bill-row";
import { useCart } from "@/components/cart/cart-provider";
import { SavingsBanner } from "@/components/cart/savings-banner";
import { DeliveryAddress } from "@/components/checkout/delivery-address";
import { InfoTip } from "@/components/ui/info-tip";
import { ThumbStrip } from "@/components/ui/thumb-strip";
import { formatPaise } from "@/lib/api";
import {
  checkoutKey,
  checkoutPhase,
  endCheckoutAttempt,
  getCheckoutPayment,
  getCheckoutPreview,
  isSettled,
  pollDelayMs,
  rememberPayment,
  rememberedPayment,
  startCheckout,
  type CheckoutPayment,
  type CheckoutPhase,
  type CheckoutPreview,
} from "@/lib/checkout";
import { TrustRequestError } from "@/lib/trust";
import { pluralize } from "@/lib/plural";

type Load = { status: "loading" } | { status: "error"; message: string } | { status: "ready"; preview: CheckoutPreview };

/** What the page is doing about a payment right now. `null` means no payment is in progress: Pay may be offered. */
type Active = { paymentId: string; phase: CheckoutPhase; /** Why we are waiting, when the backend told us. */ reason?: string } | null;

const BUTTON_DARK =
  "inline-flex min-h-11 items-center rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink";

export function CheckoutView() {
  const router = useRouter();
  const { reload: reloadCart } = useCart();
  const [load, setLoad] = useState<Load>({ status: "loading" });
  // A payment this tab already started (a refresh while paying) is picked up again, not paid a second time.
  const [active, setActive] = useState<Active>(() => {
    const remembered = rememberedPayment();
    return remembered ? { paymentId: remembered, phase: "paying" } : null;
  });
  // The connection dropped before an answer: Pay may be pressed again (same key, so never twice).
  const [notice, setNotice] = useState<string | null>(null);
  // The backend refused the payment (the cart changed, a payment is open, …): the preview must be read again first.
  const [refused, setRefused] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  // A ref, not state: two clicks in the same tick must still send one request.
  const sending = useRef(false);
  const alive = useRef(true);

  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);

  const loadPreview = useCallback(async () => {
    try {
      const preview = await getCheckoutPreview();
      if (!alive.current) return;
      setLoad({ status: "ready", preview });
      const blocker = preview.blocker;
      if (blocker?.paymentId) {
        // Another payment of yours is not settled (even one the assistant made): wait for it, never offer Pay.
        setActive({
          paymentId: blocker.paymentId,
          phase: blocker.executionState ? checkoutPhase(blocker.executionState) : "paying",
          reason: blocker.message,
        });
      }
    } catch (error) {
      if (!alive.current) return;
      setLoad({ status: "error", message: error instanceof Error ? error.message : "We couldn’t load checkout." });
    }
  }, []);

  useEffect(() => {
    // eslint-disable-next-line react-hooks/set-state-in-effect -- a one-time read of the cart from the backend on mount
    void loadPreview();
  }, [loadPreview]);

  // Follow the payment until it is settled.
  const paymentId = active?.paymentId;
  const phase = active?.phase;
  useEffect(() => {
    if (!paymentId || (phase && isSettled(phase))) return;
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let attempt = 0;

    const poll = async () => {
      let payment: CheckoutPayment | null = null;
      try {
        payment = await getCheckoutPayment(paymentId);
      } catch (error) {
        if (error instanceof TrustRequestError && error.status === 404) {
          // Not ours or gone: forget it and read the cart again.
          endCheckoutAttempt();
          if (!cancelled) {
            setActive(null);
            void loadPreview();
          }
          return;
        }
        // A network blip must not look like a failed payment: keep asking.
      }
      if (cancelled) return;
      if (payment) {
        const next = checkoutPhase(payment.executionState);
        setActive((now) => ({ paymentId, phase: next, reason: now?.reason }));
        if (next === "succeeded") {
          endCheckoutAttempt();
          void reloadCart();
          router.replace(`/orders/${encodeURIComponent(paymentId)}?placed=1`);
          return;
        }
        if (next === "failed") return;
      }
      attempt += 1;
      timer = setTimeout(poll, pollDelayMs(attempt));
    };

    timer = setTimeout(poll, firstPollDelay(phase));
    return () => {
      cancelled = true;
      if (timer) clearTimeout(timer);
    };
  }, [paymentId, phase, loadPreview, reloadCart, router]);

  async function pay(total: number) {
    if (sending.current) return;
    sending.current = true;
    setSubmitting(true);
    setNotice(null);
    try {
      const payment = await startCheckout(checkoutKey(), total);
      rememberPayment(payment.paymentId);
      setActive({ paymentId: payment.paymentId, phase: checkoutPhase(payment.executionState) });
    } catch (error) {
      if (error instanceof TrustRequestError && error.status !== 0) {
        // The backend refused: nothing was stored, so this key is still unused. Say why; Pay stays off until the
        // preview is read again, so the user never pays a total they have not seen.
        setRefused(error.message);
      } else {
        // The answer never arrived. The same key stays, so pressing Pay again cannot pay twice.
        setNotice("We couldn’t reach Limely. Check your connection and press Pay again. You won’t be charged twice.");
      }
    } finally {
      sending.current = false;
      if (alive.current) setSubmitting(false);
    }
  }

  function reloadPreview() {
    setRefused(null);
    setNotice(null);
    setLoad({ status: "loading" });
    void loadPreview();
  }

  function tryAgain() {
    endCheckoutAttempt();
    setActive(null);
    reloadPreview();
  }

  return (
    <main className="mx-auto min-h-screen w-full max-w-md px-4 pb-40 pt-5 sm:px-5">
      <header className="flex items-center gap-3">
        <Link
          href="/cart"
          aria-label="Back to cart"
          className="flex size-11 items-center justify-center rounded-full border border-line bg-white text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        >
          <ArrowLeft size={19} aria-hidden="true" />
        </Link>
        <h1 className="font-heading text-xl font-bold text-ink">Checkout</h1>
      </header>

      {load.status === "loading" && <Skeleton />}
      {load.status === "error" && (
        <section role="alert" className="mt-6 rounded-[28px] border border-line bg-white p-6">
          <p className="text-sm text-ink">{load.message}</p>
          <button type="button" onClick={tryAgain} className={`mt-4 ${BUTTON_DARK}`}>
            Try again
          </button>
        </section>
      )}
      {load.status === "ready" && (
        <Ready
          preview={load.preview}
          active={active}
          notice={notice}
          refused={refused}
          submitting={submitting}
          onPay={pay}
          onTryAgain={tryAgain}
          onReload={reloadPreview}
        />
      )}
    </main>
  );
}

/** The first look at a payment is quick; the poll loop then backs off. */
function firstPollDelay(phase: CheckoutPhase | undefined): number {
  return phase === "confirming" || phase === "review" ? 3000 : 600;
}

function Ready({
  preview,
  active,
  notice,
  refused,
  submitting,
  onPay,
  onTryAgain,
  onReload,
}: {
  preview: CheckoutPreview;
  active: Active;
  notice: string | null;
  refused: string | null;
  submitting: boolean;
  onPay: (total: number) => void;
  onTryAgain: () => void;
  onReload: () => void;
}) {
  const { cart, blocker } = preview;
  const { bill } = cart;
  const lines = cart.lines.filter((line) => line.available);
  const empty = cart.itemCount === 0 || lines.length === 0;
  const total = formatPaise(bill.toPayPaise);

  // The assistant is working on this cart: say so, never offer Pay.
  const assistantBusy = !active && blocker?.code === "assistant_task_active";
  const waiting = active?.phase === "confirming" || active?.phase === "review";
  const paying = submitting || active?.phase === "paying";
  const canPay = !empty && !blocker && !active && !submitting && !refused;

  if (empty && !active) {
    return (
      <section className="mt-10 flex flex-col items-center rounded-[28px] border border-line bg-white px-6 py-10 text-center">
        <span className="flex size-16 items-center justify-center rounded-[22px] bg-lime-tint text-success">
          <ShoppingBasket size={30} aria-hidden="true" />
        </span>
        <h2 className="mt-4 font-heading text-xl font-bold text-ink">Your cart is empty</h2>
        <p className="mt-1 text-sm text-muted">There is nothing to pay for.</p>
        <Link href="/" className={`mt-5 ${BUTTON_DARK}`}>
          Back to shop
        </Link>
      </section>
    );
  }

  return (
    <>
      <DeliveryAddress />

      {active && <Progress active={active} onTryAgain={onTryAgain} />}
      {assistantBusy && <AssistantBusy />}
      {refused && (
        <section role="alert" className="mt-4 rounded-2xl bg-amber-100 p-4 text-amber-900">
          <p className="flex items-center gap-2 text-sm font-bold">
            <TriangleAlert size={16} aria-hidden="true" /> Your cart or payment status changed
          </p>
          <p className="mt-1 text-sm">{refused} Nothing was charged.</p>
          <button type="button" onClick={onReload} className={`mt-3 ${BUTTON_DARK}`}>
            Reload preview
          </button>
        </section>
      )}
      {notice && (
        <p role="alert" className="mt-4 rounded-2xl bg-amber-100 px-4 py-3 text-sm text-amber-900">
          {notice}
        </p>
      )}

      <section
        aria-label="Payment method"
        className="mt-4 flex items-center justify-between gap-3 rounded-2xl border border-line bg-white p-4"
      >
        <div>
          <h2 className="font-heading text-base font-bold text-ink">Pay with</h2>
          <p className="text-xs text-muted">No real money moves.</p>
        </div>
        <span className="inline-flex shrink-0 items-center rounded-full bg-lime-tint px-3 py-1 text-xs font-bold text-ink">
          Demo payment
        </span>
      </section>

      <ItemsSummary lines={lines} itemCount={cart.itemCount} />

      <section aria-labelledby="checkout-bill" className="mt-4 rounded-2xl border border-line bg-white p-4">
        <h2 id="checkout-bill" className="font-heading text-base font-bold text-ink">
          Bill details
        </h2>
        <dl className="mt-3 space-y-2.5 text-sm">
          <BillRow label="Item total">
            {bill.mrpTotalPaise > bill.itemTotalPaise && (
              <span className="mr-1.5 text-muted line-through">
                <span className="sr-only">MRP </span>
                {formatPaise(bill.mrpTotalPaise)}
              </span>
            )}
            {formatPaise(bill.itemTotalPaise)}
          </BillRow>
          <BillRow
            label="Delivery fee"
            info={
              <InfoTip label="delivery fee">
                {bill.freeDelivery
                  ? "Delivery is free because your items are above the free-delivery minimum."
                  : `Delivery is free on item totals of ${formatPaise(bill.itemTotalPaise + bill.freeDeliveryShortfallPaise)} or more.`}
              </InfoTip>
            }
          >
            {bill.freeDelivery ? <span className="font-bold text-success">FREE</span> : formatPaise(bill.deliveryFeePaise)}
          </BillRow>
          <BillRow
            label="Handling fee"
            info={<InfoTip label="handling fee">A small flat fee for packing and handling your order.</InfoTip>}
          >
            {formatPaise(bill.handlingFeePaise)}
          </BillRow>
          <div className="flex items-center justify-between border-t border-line pt-3 text-base font-bold text-ink">
            <dt>To pay</dt>
            <dd>{total}</dd>
          </div>
        </dl>
      </section>

      <SavingsBanner savingsPaise={bill.savingsPaise} />

      <div className="fixed inset-x-0 bottom-0 z-20 border-t border-line bg-white/95 pb-[max(12px,env(safe-area-inset-bottom))] pt-3 backdrop-blur">
        <div className="mx-auto flex w-full max-w-md items-center gap-3 px-4 sm:px-5">
          <div className="shrink-0">
            <p className="text-xs text-muted">To pay</p>
            <p className="text-lg font-bold text-ink">{total}</p>
          </div>
          {waiting || active?.phase === "succeeded" ? (
            // No Pay button while a payment is unsettled: a second Pay could pay twice.
            <p className="flex min-h-12 flex-1 items-center justify-center rounded-full bg-line px-5 text-sm font-bold text-muted">
              {active.phase === "succeeded" ? "Paid" : "Waiting for confirmation"}
            </p>
          ) : (
            <button
              type="button"
              disabled={!canPay}
              aria-busy={paying}
              onClick={() => onPay(bill.toPayPaise)}
              className="flex min-h-12 flex-1 items-center justify-center gap-2 rounded-full bg-lime px-5 text-sm font-bold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:bg-line disabled:text-muted"
            >
              {paying ? (
                <>
                  <Loader2 size={17} className="motion-safe:animate-spin" aria-hidden="true" /> Paying…
                </>
              ) : (
                `Pay ${total}`
              )}
            </button>
          )}
        </div>
      </div>
    </>
  );
}

const PREVIEW_THUMBS = 5;

type Line = CheckoutPreview["cart"]["lines"][number];

function ItemsSummary({ lines, itemCount }: { lines: Line[]; itemCount: number }) {
  const [open, setOpen] = useState(false);
  return (
    <section aria-labelledby="checkout-items" className="mt-4 rounded-2xl border border-line bg-white p-4">
      <div className="flex items-center justify-between gap-3">
        <h2 id="checkout-items" className="font-heading text-base font-bold text-ink">
          {pluralize(itemCount, "item")}
        </h2>
        <button
          type="button"
          aria-expanded={open}
          aria-controls="checkout-item-list"
          onClick={() => setOpen((now) => !now)}
          className="inline-flex min-h-11 items-center gap-1 text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
        >
          {open ? "Hide items" : "View items"}
          <ChevronDown size={16} className={open ? "rotate-180" : ""} aria-hidden="true" />
        </button>
      </div>
      <div className="mt-1">
        <ThumbStrip
          thumbs={lines.map((line) => ({ key: line.slug, src: line.imageUrl, name: line.name }))}
          total={lines.length}
          max={PREVIEW_THUMBS}
        />
      </div>
      <ul id="checkout-item-list" hidden={!open} className="mt-3 divide-y divide-line border-t border-line">
        {lines.map((line) => (
          <li key={line.slug} className="flex items-center gap-3 py-2.5">
            <div className="min-w-0 flex-1">
              <p className="line-clamp-2 text-sm font-semibold leading-5 text-ink">{line.name}</p>
              <p className="text-xs text-muted">
                {line.unitLabel} · Qty {line.quantity}
              </p>
            </div>
            <p className="text-sm font-bold text-ink">{formatPaise(line.lineTotalPaise)}</p>
          </li>
        ))}
      </ul>
    </section>
  );
}

function Progress({ active, onTryAgain }: { active: NonNullable<Active>; onTryAgain: () => void }) {
  const { phase, reason } = active;
  if (phase === "failed") {
    return (
      <section role="alert" className="mt-4 rounded-2xl border border-red-200 bg-red-50 p-4 text-red-800">
        <p className="flex items-center gap-2 text-sm font-bold">
          <X size={16} aria-hidden="true" /> Payment didn’t go through
        </p>
        <p className="mt-1 text-sm">Nothing was charged. Your cart is unchanged.</p>
        <button type="button" onClick={onTryAgain} className={`mt-3 ${BUTTON_DARK}`}>
          Try again
        </button>
      </section>
    );
  }
  if (phase === "succeeded") {
    return (
      <section role="status" className="mt-4 rounded-2xl bg-lime-tint p-4 text-ink">
        <p className="flex items-center gap-2 text-sm font-bold">
          <Check size={16} aria-hidden="true" /> Paid. Taking you to your order…
        </p>
      </section>
    );
  }
  if (phase === "paying") {
    return (
      <section role="status" aria-live="polite" className="mt-4 rounded-2xl border border-line bg-white p-4 text-ink">
        <p className="flex items-center gap-2 text-sm font-bold">
          <Clock size={16} className="motion-safe:animate-pulse" aria-hidden="true" /> Paying…
        </p>
        <p className="mt-1 text-sm text-muted">{reason ?? "This takes a moment. Please don’t close or refresh this page."}</p>
      </section>
    );
  }
  // confirming (UNKNOWN) and review (MANUAL_REVIEW): one calm card, the reason differs.
  return (
    <section role="status" aria-live="polite" className="mt-4 rounded-2xl border border-line bg-white p-4 text-ink">
      <p className="flex items-center gap-2 text-sm font-bold">
        <ShieldAlert size={16} className="text-success" aria-hidden="true" /> Confirming your payment…
      </p>
      <p className="mt-1 text-sm text-muted">
        {reason ??
          (phase === "review"
            ? "The bank hasn’t confirmed it yet, so it is being checked by a person."
            : "The bank hasn’t answered yet. We’re asking again.")}{" "}
        Please don’t pay again. This page updates by itself.
      </p>
    </section>
  );
}

function AssistantBusy() {
  return (
    <section role="status" className="mt-4 rounded-2xl border border-line bg-white p-4 text-ink">
      <p className="flex items-center gap-2 text-sm font-bold">
        <Bot size={16} className="text-success" aria-hidden="true" /> Limely Assistant is working on your cart
      </p>
      <p className="mt-1 text-sm text-muted">You can pay once it has finished.</p>
      <Link
        href="/assistant"
        className="mt-2 inline-flex min-h-11 items-center text-sm font-semibold text-success underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
      >
        Open Limely Assistant
      </Link>
    </section>
  );
}

function Skeleton() {
  return (
    <div aria-label="Loading checkout" className="mt-5 animate-pulse space-y-4">
      <div className="h-[72px] rounded-2xl bg-line" />
      <div className="h-16 rounded-2xl bg-line" />
      <div className="h-28 rounded-2xl bg-line" />
      <div className="h-40 rounded-2xl bg-line" />
    </div>
  );
}
