"use client";

import { QuantityStepper } from "@/components/cart/quantity-stepper";
import { formatPaise } from "@/lib/api";

/** Sticky bottom bar on the product page: "Add to cart · ₹price", then a stepper once added. */
export function ProductActionBar({
  slug,
  name,
  pricePaise,
  stockQty,
}: {
  slug: string;
  name: string;
  pricePaise: number;
  stockQty: number;
}) {
  return (
    <div className="fixed inset-x-0 bottom-0 z-20 border-t border-line bg-white/95 pb-[max(12px,env(safe-area-inset-bottom))] pt-3 backdrop-blur">
      <div className="mx-auto w-full max-w-md px-4 sm:px-5">
        <QuantityStepper
          slug={slug}
          name={name}
          stockQty={stockQty}
          size="lg"
          addLabel={`Add to cart · ${formatPaise(pricePaise)}`}
        />
      </div>
    </div>
  );
}
