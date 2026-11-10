import Link from "next/link";
import {
  ArrowRight,
  MapPin,
  Search,
  ShoppingBasket,
  Sparkles,
  UserRound,
} from "lucide-react";
import { CatalogError } from "@/components/catalog-error";
import { ProductRail } from "@/components/product-rail";
import { StoreNavigation } from "@/components/store-navigation";
import { getCategories, getProducts } from "@/lib/api";

export default async function HomePage() {
  const [categoryResult, productResult] = await Promise.allSettled([
    getCategories(),
    getProducts({ sort: "popular", size: 8 }),
  ]);
  const categories =
    categoryResult.status === "fulfilled" ? categoryResult.value : null;
  const products =
    productResult.status === "fulfilled" ? productResult.value.content : null;

  return (
    <main className="mx-auto min-h-screen w-full max-w-md px-4 pb-28 pt-5 sm:px-5">
      <header>
        <div className="flex items-center justify-between">
          <Link
            href="/"
            aria-label="Limely home"
            className="font-heading text-[28px] font-bold tracking-[-0.06em] text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
          >
            Limely<span className="text-success">.</span>
          </Link>
          <button
            type="button"
            aria-label="Account"
            className="flex size-11 items-center justify-center rounded-full border border-line bg-white text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
          >
            <UserRound size={20} aria-hidden="true" />
          </button>
        </div>

        <div className="mt-3 flex items-center justify-between gap-3">
          <div className="flex min-w-0 items-center gap-2">
            <MapPin
              size={17}
              className="shrink-0 text-success"
              aria-hidden="true"
            />
            <p className="truncate text-sm font-medium text-ink">
              Delivering to Home · Indiranagar
            </p>
          </div>
          <span className="inline-flex min-h-8 shrink-0 items-center gap-1.5 rounded-full bg-lime-tint px-3 text-xs font-bold text-ink">
            <span
              className="size-1.5 rounded-full bg-success"
              aria-hidden="true"
            />
            12 min
          </span>
        </div>

        <label className="mt-5 flex min-h-12 items-center gap-3 rounded-2xl border border-line bg-white px-4 shadow-sm focus-within:ring-2 focus-within:ring-ink">
          <Search
            size={19}
            className="shrink-0 text-muted"
            aria-hidden="true"
          />
          <span className="sr-only">Search groceries</span>
          <input
            type="search"
            placeholder="Search fruits, milk, snacks..."
            className="min-w-0 flex-1 bg-transparent text-sm text-ink outline-none placeholder:text-muted"
          />
          <kbd
            aria-hidden="true"
            className="hidden rounded-md bg-ground px-2 py-1 text-[10px] text-muted sm:inline"
          >
            ⌘ K
          </kbd>
        </label>
      </header>

      <section
        className="mt-5 overflow-hidden rounded-[26px] bg-lime p-5 text-ink shadow-[0_8px_24px_rgba(18,20,16,0.08)]"
        aria-labelledby="promo-title"
      >
        <div className="flex items-start justify-between gap-4">
          <div className="max-w-[240px]">
            <span className="inline-flex items-center gap-1.5 rounded-full bg-ink/10 px-2.5 py-1 text-[11px] font-bold uppercase tracking-wide text-ink">
              <Sparkles size={13} aria-hidden="true" /> InstantTrust protected
            </span>
            <h1
              id="promo-title"
              className="mt-3 font-heading text-[26px] font-bold leading-[1.08] tracking-[-0.04em] text-ink"
            >
              Your weekly restock, done for you
            </h1>
            <Link
              href="/assistant"
              className="mt-4 inline-flex min-h-11 items-center gap-2 text-sm font-bold text-ink underline decoration-ink/50 underline-offset-4 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
            >
              Try the assistant <ArrowRight size={16} aria-hidden="true" />
            </Link>
          </div>
          <div
            className="mt-2 flex size-[74px] shrink-0 items-center justify-center rounded-[24px] bg-ink text-lime"
            aria-hidden="true"
          >
            <ShoppingBasket size={34} strokeWidth={1.7} />
          </div>
        </div>
      </section>

      <section
        id="categories"
        className="mt-7"
        aria-labelledby="categories-title"
      >
        <div className="mb-3 flex items-end justify-between">
          <div>
            <p className="text-xs font-semibold uppercase tracking-[0.13em] text-muted">
              The good stuff
            </p>
            <h2
              id="categories-title"
              className="mt-1 font-heading text-xl font-bold tracking-tight text-ink"
            >
              Shop by category
            </h2>
          </div>
          <Link
            href="/#categories"
            className="inline-flex min-h-11 items-center text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
          >
            View all
          </Link>
        </div>
        {categories ? (
          <div className="grid grid-cols-4 gap-x-2 gap-y-3">
            {categories.map((category) => (
              <Link
                key={category.id}
                href={`/category/${category.slug}`}
                className="group flex min-h-[92px] flex-col items-center justify-center gap-2 rounded-2xl border border-line bg-white px-1.5 py-3 text-center transition-colors hover:border-lime hover:bg-lime-tint focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
              >
                <span className="flex size-10 items-center justify-center rounded-full bg-lime-tint text-success transition-colors group-hover:bg-lime">
                  <ShoppingBasket size={19} aria-hidden="true" />
                </span>
                <span className="text-[11px] font-semibold leading-tight text-ink">
                  {category.name}
                </span>
              </Link>
            ))}
          </div>
        ) : (
          <CatalogError
            message={
              categoryResult.status === "rejected"
                ? categoryResult.reason.message
                : "Categories are unavailable."
            }
          />
        )}
      </section>

      <section className="mt-8">
        {products ? (
          <ProductRail products={products} />
        ) : (
          <CatalogError
            message={
              productResult.status === "rejected"
                ? productResult.reason.message
                : "Products are unavailable."
            }
          />
        )}
      </section>

      <Link
        href="/assistant"
        aria-label="Try the Limely assistant"
        className="fixed bottom-[88px] right-4 z-10 flex min-h-12 items-center gap-2 rounded-full bg-ink px-4 text-sm font-semibold text-white shadow-lg transition-transform hover:scale-[1.03] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink sm:right-[calc(50%-208px)]"
      >
        <Sparkles size={17} aria-hidden="true" /> Ask Limely
      </Link>
      <StoreNavigation />
    </main>
  );
}
