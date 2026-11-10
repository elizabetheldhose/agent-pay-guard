"use client";

import Image from "next/image";
import Link from "next/link";
import { QuantityStepper } from "@/components/cart/quantity-stepper";
import { formatPaise, type ProductListDto } from "@/lib/api";

export function ProductCard({
  product,
  layout = "rail",
}: {
  product: ProductListDto;
  layout?: "rail" | "grid";
}) {
  return (
    <article
      className={`${layout === "rail" ? "w-[148px] shrink-0" : "w-full"} flex flex-col rounded-2xl border border-line bg-white p-2.5 shadow-[0_3px_14px_rgba(18,20,16,0.04)]`}
    >
      <Link
        href={`/product/${product.slug}`}
        className="rounded-xl focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
      >
        <div className="relative mb-2 flex h-[112px] items-center justify-center overflow-hidden rounded-xl bg-lime-tint">
          {product.imageUrl ? (
            <Image
              src={product.imageUrl}
              alt=""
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
      </Link>
      <p className="mt-0.5 text-xs text-muted">{product.unitLabel}</p>
      <div className="mt-1.5 flex items-baseline gap-1.5">
        <p className="whitespace-nowrap text-sm font-semibold text-ink">
          {formatPaise(product.pricePaise)}
        </p>
        {product.mrpPaise !== null && product.mrpPaise > product.pricePaise && (
          <p className="text-[11px] text-muted line-through">
            <span className="sr-only">MRP </span>
            {formatPaise(product.mrpPaise)}
          </p>
        )}
      </div>
      <div className="mt-auto pt-2">
        <QuantityStepper
          slug={product.slug}
          name={product.name}
          stockQty={product.stockQty}
        />
      </div>
    </article>
  );
}
