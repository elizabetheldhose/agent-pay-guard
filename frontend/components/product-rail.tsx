"use client";

import { useState } from "react";
import type { ProductListDto } from "@/lib/api";
import { ProductCard } from "@/components/product-card";

const tabs = ["Order again", "Best prices", "Trending now"] as const;

export function ProductRail({
  products,
  title = "Repeat & save",
}: {
  products: ProductListDto[];
  title?: string;
}) {
  const [selectedTab, setSelectedTab] = useState<(typeof tabs)[number]>(
    tabs[0],
  );

  return (
    <section aria-labelledby="product-rail-title">
      <div className="flex items-end justify-between gap-3">
        <div>
          <p className="text-xs font-semibold uppercase tracking-[0.13em] text-muted">
            Your picks
          </p>
          <h2
            id="product-rail-title"
            className="mt-1 font-heading text-xl font-bold tracking-tight text-ink"
          >
            {title}
          </h2>
        </div>
        <a
          href="#products"
          className="min-h-11 inline-flex items-center text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
        >
          See all
        </a>
      </div>

      {title === "Repeat & save" && (
        <div
          className="mt-3 flex gap-2 overflow-x-auto pb-1"
          role="tablist"
          aria-label="Product suggestions"
        >
          {tabs.map((tab) => (
            <button
              key={tab}
              type="button"
              role="tab"
              aria-selected={selectedTab === tab}
              onClick={() => setSelectedTab(tab)}
              className={`min-h-11 shrink-0 rounded-full border px-4 text-sm font-semibold focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink ${
                selectedTab === tab
                  ? "border-ink bg-ink text-white"
                  : "border-line bg-white text-muted"
              }`}
            >
              {tab}
            </button>
          ))}
        </div>
      )}

      <div
        id="products"
        className="mt-4 flex gap-3 overflow-x-auto pb-2 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
        aria-label="Product suggestions"
      >
        {products.length ? (
          products.map((product) => (
            <ProductCard key={product.id} product={product} />
          ))
        ) : (
          <p className="w-full rounded-2xl border border-line bg-white p-5 text-sm text-muted">
            No products to show yet.
          </p>
        )}
      </div>
    </section>
  );
}
