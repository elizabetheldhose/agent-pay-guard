import Link from "next/link";
import { ArrowLeft, ShoppingBasket } from "lucide-react";
import { notFound } from "next/navigation";
import { CartBar } from "@/components/cart/cart-bar";
import { CatalogError } from "@/components/catalog-error";
import { ProductCard } from "@/components/product-card";
import { StoreNavigation } from "@/components/store-navigation";
import { getCategories, getProducts } from "@/lib/api";

export default async function CategoryPage({
  params,
}: PageProps<"/category/[slug]">) {
  const { slug } = await params;
  let categories;
  try {
    categories = await getCategories();
  } catch (error) {
    return (
      <CategoryError
        message={
          error instanceof Error ? error.message : "Categories are unavailable."
        }
      />
    );
  }

  const category = categories.find((item) => item.slug === slug);
  if (!category) notFound();

  let result;
  try {
    result = await getProducts({
      category: slug,
      sort: "popular",
      size: 50,
    });
  } catch (error) {
    return (
      <CategoryError
        message={
          error instanceof Error ? error.message : "Products are unavailable."
        }
      />
    );
  }

  return (
    <main className="mx-auto min-h-screen w-full max-w-md px-4 pb-[calc(13rem+env(safe-area-inset-bottom))] pt-5 sm:px-5">
      <header className="flex items-center gap-3">
        <Link
          href="/"
          aria-label="Back to home"
          className="flex size-11 items-center justify-center rounded-full border border-line bg-white text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        >
          <ArrowLeft size={19} aria-hidden="true" />
        </Link>
        <div>
          <p className="text-xs font-semibold uppercase tracking-[0.12em] text-muted">
            Limely Market
          </p>
          <h1 className="font-heading text-xl font-bold text-ink">
            {category.name}
          </h1>
        </div>
      </header>
      <div className="mt-5 flex items-center justify-between rounded-2xl bg-lime-tint px-4 py-3 text-sm text-ink">
        <span>{result.totalElements} fresh picks</span>
        <span className="inline-flex items-center gap-1.5 font-semibold">
          <ShoppingBasket size={16} aria-hidden="true" /> 12 min delivery
        </span>
      </div>
      {result.content.length ? (
        <section
          aria-label={`${category.name} products`}
          className="mt-4 grid grid-cols-2 gap-3"
        >
          {result.content.map((product) => (
            <ProductCard key={product.id} product={product} layout="grid" />
          ))}
        </section>
      ) : (
        <p className="mt-5 rounded-2xl border border-line bg-white p-5 text-sm text-muted">
          No products in this category just yet.
        </p>
      )}
      <CartBar />
      <StoreNavigation />
    </main>
  );
}

function CategoryError({ message }: { message: string }) {
  return (
    <main className="mx-auto min-h-screen w-full max-w-md px-4 pt-6">
      <Link
        href="/"
        className="mb-5 inline-flex min-h-11 items-center gap-2 text-sm font-semibold text-success"
      >
        <ArrowLeft size={17} aria-hidden="true" /> Back to Limely
      </Link>
      <CatalogError message={message} />
    </main>
  );
}
