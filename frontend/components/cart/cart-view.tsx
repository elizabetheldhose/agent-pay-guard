"use client";

import Image from "next/image";
import Link from "next/link";
import {
  ArrowLeft,
  BadgePercent,
  ChevronRight,
  Clock3,
  House,
  ShoppingBasket,
  Truck,
} from "lucide-react";
import { Suspense } from "react";
import { useAuth } from "@/components/auth/auth-provider";
import { useCart } from "@/components/cart/cart-provider";
import { MergeNotice } from "@/components/cart/merge-notice";
import { loginHref } from "@/lib/auth";
import { QuantityStepper } from "@/components/cart/quantity-stepper";
import { formatPaise } from "@/lib/api";
import type { Cart, CartLine } from "@/lib/cart";

export function CartView() {
  const { cart, status, reload } = useCart();

  return (
    <main className="mx-auto min-h-screen w-full max-w-md px-4 pb-36 pt-5 sm:px-5">
      <header className="flex items-center gap-3">
        <Link
          href="/"
          aria-label="Back to shop"
          className="flex size-11 items-center justify-center rounded-full border border-line bg-white text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        >
          <ArrowLeft size={19} aria-hidden="true" />
        </Link>
        <div>
          <h1 className="font-heading text-xl font-bold text-ink">Your cart</h1>
          {cart && cart.itemCount > 0 && (
            <p className="text-xs font-medium text-muted">
              {cart.itemCount} {cart.itemCount === 1 ? "item" : "items"}
            </p>
          )}
        </div>
      </header>

      <Suspense fallback={null}>
        <MergeNotice />
      </Suspense>

      {status === "loading" && <CartSkeleton />}

      {status === "error" && !cart && (
        <div
          role="alert"
          className="mt-6 rounded-2xl border border-line bg-white p-5 text-sm text-muted"
        >
          <p className="font-semibold text-ink">We couldn’t load your cart.</p>
          <button
            type="button"
            onClick={() => reload()}
            className="mt-3 inline-flex min-h-11 items-center rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
          >
            Try again
          </button>
        </div>
      )}

      {cart && cart.lines.length === 0 && <EmptyCart />}
      {cart && cart.lines.length > 0 && <FilledCart cart={cart} />}
    </main>
  );
}

function FilledCart({ cart }: { cart: Cart }) {
  const { bill } = cart;
  const canPay = cart.itemCount > 0;
  // Paying requires an account; guests sign in first and come back to checkout.
  const { status: authStatus } = useAuth();
  const payHref = authStatus === "signedIn" ? "/checkout" : loginHref("/checkout");

  return (
    <>
      <section
        aria-label="Delivery address"
        className="mt-5 flex items-center gap-3 rounded-2xl border border-line bg-white p-4"
      >
        <span className="flex size-10 shrink-0 items-center justify-center rounded-full bg-lime-tint text-success">
          <House size={19} aria-hidden="true" />
        </span>
        <div className="min-w-0 flex-1">
          <p className="text-sm font-bold text-ink">Delivering to Home</p>
          <p className="truncate text-xs text-muted">
            Indiranagar, Bengaluru
          </p>
        </div>
        <span className="inline-flex shrink-0 items-center gap-1 rounded-full bg-lime-tint px-2.5 py-1 text-xs font-bold text-ink">
          <Clock3 size={13} aria-hidden="true" /> 12 min
        </span>
      </section>

      {!bill.freeDelivery && bill.itemTotalPaise > 0 && (
        <p className="mt-3 flex items-center gap-2 rounded-2xl bg-lime-tint px-4 py-3 text-sm text-ink">
          <Truck size={17} className="shrink-0 text-success" aria-hidden="true" />
          <span>
            Add{" "}
            <strong>{formatPaise(bill.freeDeliveryShortfallPaise)}</strong>{" "}
            more for FREE delivery
          </span>
        </p>
      )}

      <section
        aria-labelledby="cart-items-title"
        className="mt-4 rounded-2xl border border-line bg-white"
      >
        <h2 id="cart-items-title" className="sr-only">
          Items
        </h2>
        <ul className="divide-y divide-line">
          {cart.lines.map((line) => (
            <CartRow key={line.slug} line={line} />
          ))}
        </ul>
      </section>

      {bill.savingsPaise > 0 && (
        <p className="mt-4 flex items-center gap-2 rounded-2xl bg-success px-4 py-3 text-sm font-semibold text-white">
          <BadgePercent size={18} aria-hidden="true" />
          You save {formatPaise(bill.savingsPaise)} on this order
        </p>
      )}

      <section
        aria-labelledby="bill-title"
        className="mt-4 rounded-2xl border border-line bg-white p-4"
      >
        <h2 id="bill-title" className="font-heading text-base font-bold text-ink">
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
          <BillRow label="Delivery fee">
            {bill.freeDelivery ? (
              <span className="font-bold text-success">FREE</span>
            ) : (
              formatPaise(bill.deliveryFeePaise)
            )}
          </BillRow>
          <BillRow label="Handling fee">
            {formatPaise(bill.handlingFeePaise)}
          </BillRow>
          <div className="flex items-center justify-between border-t border-line pt-3 text-base font-bold text-ink">
            <dt>To pay</dt>
            <dd>{formatPaise(bill.toPayPaise)}</dd>
          </div>
        </dl>
      </section>

      <div className="fixed inset-x-0 bottom-0 z-20 border-t border-line bg-white/95 pb-[max(12px,env(safe-area-inset-bottom))] pt-3 backdrop-blur">
        <div className="mx-auto flex w-full max-w-md items-center gap-3 px-4 sm:px-5">
          <div className="shrink-0">
            <p className="text-xs text-muted">To pay</p>
            <p className="text-lg font-bold text-ink">
              {formatPaise(bill.toPayPaise)}
            </p>
          </div>
          {canPay ? (
            <Link
              href={payHref}
              className="flex min-h-12 flex-1 items-center justify-center gap-1 rounded-full bg-lime px-5 text-sm font-bold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
            >
              Proceed to pay <ChevronRight size={17} aria-hidden="true" />
            </Link>
          ) : (
            <span
              aria-disabled="true"
              className="flex min-h-12 flex-1 items-center justify-center rounded-full bg-line px-5 text-sm font-bold text-muted"
            >
              No items available to pay for
            </span>
          )}
        </div>
      </div>
    </>
  );
}

function CartRow({ line }: { line: CartLine }) {
  const hasMrp = line.mrpPaise !== null && line.mrpPaise > line.unitPricePaise;
  return (
    <li className={`flex gap-3 p-3 ${line.available ? "" : "opacity-70"}`}>
      <Link
        href={`/product/${line.slug}`}
        className="relative flex size-16 shrink-0 items-center justify-center overflow-hidden rounded-xl bg-lime-tint focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        aria-label={line.name}
      >
        {line.imageUrl ? (
          <Image
            src={line.imageUrl}
            alt=""
            fill
            sizes="64px"
            unoptimized
            className="object-cover"
          />
        ) : (
          <span
            aria-hidden="true"
            className="font-heading text-xl font-semibold text-ink/35"
          >
            {line.name.slice(0, 1)}
          </span>
        )}
      </Link>
      <div className="min-w-0 flex-1">
        <p className="line-clamp-2 text-sm font-semibold leading-5 text-ink">
          {line.name}
        </p>
        <p className="text-xs text-muted">{line.unitLabel}</p>
        {line.priceChanged && line.available && (
          <p className="mt-1 text-xs font-medium text-success">
            Price changed from {formatPaise(line.priceAtAddPaise)} to{" "}
            {formatPaise(line.unitPricePaise)}
          </p>
        )}
        {!line.available && (
          <p className="mt-1 text-xs font-semibold text-ink">
            Currently unavailable · not included in your bill
          </p>
        )}
        {line.available && line.quantity > line.maxQuantity && (
          <p className="mt-1 text-xs font-semibold text-ink">
            Only {line.maxQuantity} left in stock
          </p>
        )}
      </div>
      <div className="flex w-[120px] shrink-0 flex-col items-end gap-1.5">
        <QuantityStepper slug={line.slug} name={line.name} />
        <p className="text-sm font-bold text-ink">
          {formatPaise(line.lineTotalPaise)}
        </p>
        {hasMrp && (
          <p className="-mt-1.5 text-[11px] text-muted line-through">
            <span className="sr-only">MRP </span>
            {formatPaise(line.mrpPaise! * line.quantity)}
          </p>
        )}
      </div>
    </li>
  );
}

function BillRow({
  label,
  children,
}: {
  label: string;
  children: React.ReactNode;
}) {
  return (
    <div className="flex items-center justify-between text-ink">
      <dt className="text-muted">{label}</dt>
      <dd>{children}</dd>
    </div>
  );
}

function EmptyCart() {
  return (
    <section className="mt-10 flex flex-col items-center rounded-[28px] border border-line bg-white px-6 py-10 text-center">
      <span className="flex size-16 items-center justify-center rounded-[22px] bg-lime-tint text-success">
        <ShoppingBasket size={30} aria-hidden="true" />
      </span>
      <h2 className="mt-4 font-heading text-xl font-bold text-ink">
        Your cart is empty
      </h2>
      <p className="mt-1 text-sm text-muted">
        Fresh groceries are a tap away.
      </p>
      <Link
        href="/"
        className="mt-5 inline-flex min-h-11 items-center rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
      >
        Start shopping
      </Link>
    </section>
  );
}

function CartSkeleton() {
  return (
    <div aria-label="Loading cart" className="mt-5 animate-pulse space-y-4">
      <div className="h-[72px] rounded-2xl bg-line" />
      <div className="h-56 rounded-2xl bg-line" />
      <div className="h-40 rounded-2xl bg-line" />
    </div>
  );
}
