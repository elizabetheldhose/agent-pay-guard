"use client";

import Link from "next/link";
import { ChevronRight, ShoppingBasket } from "lucide-react";
import { useCart } from "@/components/cart/cart-provider";
import { formatPaise } from "@/lib/api";
import { pluralize } from "@/lib/plural";

/**
 * Floating "View cart" bar for shop pages. Hidden while the cart is empty or still loading.
 * `offset` lifts it above other fixed bottom UI (the store navigation or a sticky action bar).
 */
export function CartBar({
  offset = "nav",
}: {
  offset?: "nav" | "action";
}) {
  const { cart } = useCart();
  if (!cart || cart.itemCount === 0) return null;

  const bottom = offset === "nav" ? "bottom-[84px]" : "bottom-[96px]";
  return (
    <Link
      href="/cart"
      className={`fixed inset-x-0 ${bottom} z-30 mx-auto flex min-h-14 w-[min(100%-24px,420px)] items-center justify-between gap-3 rounded-2xl bg-success px-4 py-2 text-white shadow-[0_10px_30px_rgba(18,20,16,0.25)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink`}
    >
      <span className="flex items-center gap-3">
        <span className="flex size-9 items-center justify-center rounded-xl bg-white/15">
          <ShoppingBasket size={19} aria-hidden="true" />
        </span>
        <span className="flex flex-col leading-tight">
          <span className="text-sm font-bold">
            {pluralize(cart.itemCount, "item")}
          </span>
          <span className="text-xs text-white/85">
            {formatPaise(cart.bill.toPayPaise)} to pay
          </span>
        </span>
      </span>
      <span className="inline-flex items-center gap-1 text-sm font-bold">
        View cart <ChevronRight size={17} aria-hidden="true" />
      </span>
    </Link>
  );
}

/** True when the cart bar is showing, so other floating UI can move out of its way. */
export function useCartBarVisible(): boolean {
  const { cart } = useCart();
  return Boolean(cart && cart.itemCount > 0);
}
