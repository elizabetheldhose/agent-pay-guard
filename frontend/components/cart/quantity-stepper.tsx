"use client";

import { Minus, Plus } from "lucide-react";
import { useCart } from "@/components/cart/cart-provider";

/**
 * "Add" button that becomes a − qty + stepper once the product is in the cart.
 * Every button is at least 44×44px and disabled while a request for this product is in flight.
 */
export function QuantityStepper({
  slug,
  name,
  stockQty,
  size = "md",
  addLabel = "Add",
}: {
  slug: string;
  name: string;
  /** Catalog stock, used before the product is in the cart. */
  stockQty?: number;
  size?: "md" | "lg";
  addLabel?: string;
}) {
  const { lineFor, isPending, increment, setQuantity } = useCart();
  const line = lineFor(slug);
  const pending = isPending(slug);
  const height = size === "lg" ? "min-h-12" : "min-h-11";

  if (!line) {
    const soldOut = stockQty !== undefined && stockQty <= 0;
    return (
      <button
        type="button"
        onClick={() => increment(slug)}
        disabled={pending || soldOut}
        aria-label={soldOut ? `${name} is out of stock` : `Add ${name} to cart`}
        className={`${height} flex w-full items-center justify-center gap-1.5 rounded-full bg-lime px-4 text-sm font-bold text-ink transition-transform hover:scale-[1.02] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:cursor-not-allowed disabled:opacity-60 disabled:hover:scale-100`}
      >
        {soldOut ? (
          "Out of stock"
        ) : (
          <>
            <Plus size={17} aria-hidden="true" /> {addLabel}
          </>
        )}
      </button>
    );
  }

  const atMax = line.quantity >= line.maxQuantity;
  return (
    <div
      role="group"
      aria-label={`${name} quantity`}
      aria-busy={pending}
      className={`${height} flex w-full items-center justify-between rounded-full bg-ink text-white`}
    >
      <button
        type="button"
        onClick={() => setQuantity(slug, line.quantity - 1)}
        disabled={pending}
        aria-label={`Remove one ${name}`}
        className="flex size-11 shrink-0 items-center justify-center rounded-full focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:opacity-50"
      >
        <Minus size={17} aria-hidden="true" />
      </button>
      <span className="min-w-6 text-center text-sm font-bold tabular-nums">
        {line.quantity}
      </span>
      <button
        type="button"
        onClick={() => increment(slug)}
        disabled={pending || atMax || !line.available}
        aria-label={
          atMax ? `Maximum quantity of ${name} reached` : `Add one ${name}`
        }
        className="flex size-11 shrink-0 items-center justify-center rounded-full focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:opacity-50"
      >
        <Plus size={17} aria-hidden="true" />
      </button>
    </div>
  );
}
