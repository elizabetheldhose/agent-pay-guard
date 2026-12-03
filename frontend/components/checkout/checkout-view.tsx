"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import { ArrowLeft, Check, Clock, Info, ShieldAlert, X } from "lucide-react";
import { useCart } from "@/components/cart/cart-provider";
import { DeliveryAddress } from "@/components/checkout/delivery-address";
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
  type CheckoutBlocker,
  type CheckoutPayment,
  type CheckoutPhase,
  type CheckoutPreview,
} from "@/lib/checkout";
import { TrustRequestError } from "@/lib/trust";

type Load = { status: "loading" } | { status: "error"; message: string } | { status: "ready"; preview: CheckoutPreview };

/** What the page is doing about a payment right now. `null` means no payment is in progress: Pay may be offered. */
type Active = { paymentId: string; phase: CheckoutPhase } | null;

export function CheckoutView() {
  const router = useRouter();
  const { reload: reloadCart } = useCart();
  const [load, setLoad] = useState<Load>({ status: "loading" });
  // A payment this tab already started (a refresh while paying) is picked up again, not paid a second time.
  const [active, setActive] = useState<Active>(() => {
    const remembered = rememberedPayment();
    return remembered ? { paymentId: remembered, phase: "paying" } : null;
  });
  const [notice, setNotice] = useState<string | null>(null);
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
        setActive({ paymentId: blocker.paymentId, phase: blocker.executionState ? checkoutPhase(blocker.executionState) : "paying" });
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
        setActive({ paymentId, phase: next });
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
        // The backend refused: nothing was stored, so this key is still unused. Show why and read the cart again.
        setNotice(error.message);
        await loadPreview();
      } else {
        // The answer never arrived. The same key stays, so pressing Pay again cannot pay twice.
        setNotice("We couldn’t reach Limely. Check your connection and press Pay again. You won’t be charged twice.");
      }
    } finally {
      sending.current = false;
      if (alive.current) setSubmitting(false);
    }
  }

  function tryAgain() {
    endCheckoutAttempt();
    setActive(null);
    setNotice(null);
    setLoad({ status: "loading" });
    void loadPreview();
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
        <h1 className="font-heading text-2xl font-bold tracking-tight text-ink">Checkout</h1>
      </header>

      {load.status === "loading" && <Skeleton />}
      {load.status === "error" && (
        <section role="alert" className="mt-6 rounded-[28px] border border-line bg-white p-6">
          <p className="text-sm text-ink">{load.message}</p>
          <button
            type="button"
            onClick={tryAgain}
            className="mt-4 inline-flex min-h-11 items-center rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
          >
            Try again
          </button>
        </section>
      )}
      {load.status === "ready" && (
        <Ready
          preview={load.preview}
          active={active}
          notice={notice}
          submitting={submitting}
          onPay={pay}
          onTryAgain={tryAgain}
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
  submitting,
  onPay,
  onTryAgain,
}: {
  preview: CheckoutPreview;
  active: Active;
  notice: string | null;
  submitting: boolean;
  onPay: (total: number) => void;
  onTryAgain: () => void;
}) {
  const { cart, blocker } = preview;
  const { bill } = cart;
  const lines = cart.lines.filter((line) => line.available);
  const empty = cart.itemCount === 0 || lines.length === 0;
  const progress = active ? <Progress phase={active.phase} onTryAgain={onTryAgain} /> : null;

  // The assistant is working on this cart: say so, never offer Pay.
  const assistantBusy = !active && blocker?.code === "assistant_task_active";
  const inFlight = active !== null && active.phase !== "failed";
  const canPay = !empty && !blocker && !active && !submitting;

  if (empty && !active) {
    return (
      <section className="mt-10 rounded-[28px] border border-line bg-white p-6 text-center">
        <h2 className="font-heading text-xl font-bold text-ink">Your cart is empty</h2>
        <p className="mt-1 text-sm text-muted">There is nothing to pay for.</p>
        <Link
          href="/orders"
          className="mt-5 inline-flex min-h-11 items-center rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        >
          See your orders
        </Link>
      </section>
    );
  }

  return (
    <>
      <DeliveryAddress />

      {progress}
      {assistantBusy && <BlockerNote blocker={blocker} />}
      {notice && (
        <p role="alert" className="mt-4 rounded-2xl bg-amber-100 px-4 py-3 text-sm text-amber-900">
          {notice}
        </p>
      )}

      <section aria-labelledby="checkout-items" className="mt-4 rounded-2xl border border-line bg-white">
        <h2 id="checkout-items" className="sr-only">
          Items
        </h2>
        <ul className="divide-y divide-line">
          {lines.map((line) => (
            <li key={line.slug} className="flex items-center gap-3 p-3">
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

      <section aria-labelledby="checkout-bill" className="mt-4 rounded-2xl border border-line bg-white p-4">
        <h2 id="checkout-bill" className="font-heading text-base font-bold text-ink">
          Bill details
        </h2>
        <dl className="mt-3 space-y-2.5 text-sm">
          <Row label="Item total">{formatPaise(bill.itemTotalPaise)}</Row>
          <Row label="Delivery fee">
            {bill.freeDelivery ? <span className="font-bold text-success">FREE</span> : formatPaise(bill.deliveryFeePaise)}
          </Row>
          <Row label="Handling fee">{formatPaise(bill.handlingFeePaise)}</Row>
          <div className="flex items-center justify-between border-t border-line pt-3 text-base font-bold text-ink">
            <dt>To pay</dt>
            <dd>{formatPaise(bill.toPayPaise)}</dd>
          </div>
        </dl>
      </section>

      <p className="mt-4 flex items-start gap-2 rounded-2xl bg-lime-tint px-4 py-3 text-sm text-ink">
        <Info size={17} className="mt-0.5 shrink-0 text-success" aria-hidden="true" />
        <span>
          <strong>Demo payment.</strong> No real money moves, and you don’t need to enter any card or UPI details.
        </span>
      </p>

      <div className="fixed inset-x-0 bottom-0 z-20 border-t border-line bg-white/95 pb-[max(12px,env(safe-area-inset-bottom))] pt-3 backdrop-blur">
        <div className="mx-auto flex w-full max-w-md items-center gap-3 px-4 sm:px-5">
          <div className="shrink-0">
            <p className="text-xs text-muted">To pay</p>
            <p className="text-lg font-bold text-ink">{formatPaise(bill.toPayPaise)}</p>
          </div>
          {inFlight ? (
            <span
              aria-disabled="true"
              className="flex min-h-12 flex-1 items-center justify-center rounded-full bg-line px-5 text-sm font-bold text-muted"
            >
              {active.phase === "paying" ? "Paying…" : active.phase === "succeeded" ? "Paid" : "Confirming your payment…"}
            </span>
          ) : (
            <button
              type="button"
              disabled={!canPay}
              onClick={() => onPay(bill.toPayPaise)}
              className="flex min-h-12 flex-1 items-center justify-center rounded-full bg-lime px-5 text-sm font-bold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:bg-line disabled:text-muted"
            >
              {submitting ? "Paying…" : "Pay (demo payment)"}
            </button>
          )}
        </div>
      </div>
    </>
  );
}

function Progress({ phase, onTryAgain }: { phase: CheckoutPhase; onTryAgain: () => void }) {
  if (phase === "failed") {
    return (
      <section role="alert" className="mt-4 rounded-2xl bg-red-50 p-4 text-red-800">
        <p className="flex items-center gap-2 text-sm font-bold">
          <X size={16} aria-hidden="true" /> Payment didn’t go through
        </p>
        <p className="mt-1 text-sm">Nothing was charged and your cart is unchanged. You can try again.</p>
        <button
          type="button"
          onClick={onTryAgain}
          className="mt-3 inline-flex min-h-11 items-center rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        >
          Try again
        </button>
      </section>
    );
  }
  if (phase === "review") {
    return (
      <section role="status" className="mt-4 rounded-2xl bg-amber-100 p-4 text-amber-900">
        <p className="flex items-center gap-2 text-sm font-bold">
          <ShieldAlert size={16} aria-hidden="true" /> Your payment needs a review
        </p>
        <p className="mt-1 text-sm">
          We couldn’t confirm it yet. Please don’t pay again. We’ll update this page when it is settled.
        </p>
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
  return (
    <section role="status" aria-live="polite" className="mt-4 rounded-2xl bg-ground p-4 text-ink">
      <p className="flex items-center gap-2 text-sm font-bold">
        <Clock size={16} className="motion-safe:animate-pulse" aria-hidden="true" />
        {phase === "paying" ? "Paying…" : "Confirming your payment…"}
      </p>
      <p className="mt-1 text-sm text-muted">
        {phase === "paying"
          ? "This takes a moment. Please don’t close or refresh this page."
          : "The bank hasn’t answered yet. We’re asking again. Please don’t pay twice."}
      </p>
    </section>
  );
}

function BlockerNote({ blocker }: { blocker: CheckoutBlocker }) {
  return (
    <section role="status" className="mt-4 rounded-2xl bg-amber-100 p-4 text-amber-900">
      <p className="flex items-center gap-2 text-sm font-bold">
        <ShieldAlert size={16} aria-hidden="true" /> {blocker.message}
      </p>
      <p className="mt-1 text-sm">You can pay once it has finished.</p>
      <Link
        href="/assistant"
        className="mt-2 inline-flex min-h-11 items-center text-sm font-semibold underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
      >
        Open Limely Assistant
      </Link>
    </section>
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

function Skeleton() {
  return (
    <div aria-label="Loading checkout" className="mt-5 animate-pulse space-y-4">
      <div className="h-[72px] rounded-2xl bg-line" />
      <div className="h-40 rounded-2xl bg-line" />
      <div className="h-40 rounded-2xl bg-line" />
    </div>
  );
}
