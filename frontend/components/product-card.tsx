"use client";

import Image from "next/image";
import { Check, Plus } from "lucide-react";
import { useState } from "react";
import { formatPaise, type ProductListDto } from "@/lib/api";

export function ProductCard({
  product,
  layout = "rail",
}: {
  product: ProductListDto;
  layout?: "rail" | "grid";
}) {
  const [added, setAdded] = useState(false);

  return (
    <article
      className={`${layout === "rail" ? "w-[148px] shrink-0" : "w-full"} rounded-2xl border border-line bg-white p-2.5 shadow-[0_3px_14px_rgba(18,20,16,0.04)]`}
    >
      <div className="relative mb-2 flex h-[112px] items-center justify-center overflow-hidden rounded-xl bg-lime-tint">
        {product.imageUrl ? (
          <Image
            src={product.imageUrl}
            alt={product.name}
            fill
            sizes="148px"
            unoptimized
            className="object-cover"
          />
        ) : (
          <span
            aria-hidden="true"
            className="text-3xl font-heading font-semibold text-ink/35"
          >
            {product.name.slice(0, 1)}
          </span>
        )}
      </div>
      <h3 className="line-clamp-2 min-h-10 text-sm font-semibold leading-5 text-ink">
        {product.name}
      </h3>
      <p className="mt-0.5 text-xs text-muted">{product.unitLabel}</p>
      <div className="mt-2 flex min-h-11 items-center justify-between gap-1">
        <div className="min-w-0">
          <p className="whitespace-nowrap text-sm font-semibold text-ink">
            {formatPaise(product.pricePaise)}
          </p>
          {product.mrpPaise !== null &&
            product.mrpPaise > product.pricePaise && (
              <p className="text-[11px] text-muted line-through">
                {formatPaise(product.mrpPaise)}
              </p>
            )}
        </div>
        <button
          type="button"
          onClick={() => setAdded((current) => !current)}
          aria-label={
            added
              ? `Remove ${product.name} from basket`
              : `Add ${product.name} to basket`
          }
          aria-pressed={added}
          className="flex size-11 shrink-0 items-center justify-center rounded-full bg-lime text-ink transition-transform hover:scale-105 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        >
          {added ? (
            <Check size={18} aria-hidden="true" />
          ) : (
            <Plus size={19} aria-hidden="true" />
          )}
        </button>
      </div>
    </article>
  );
}
