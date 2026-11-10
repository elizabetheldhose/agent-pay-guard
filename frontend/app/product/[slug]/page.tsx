import Image from "next/image";
import Link from "next/link";
import { notFound } from "next/navigation";
import { ArrowLeft, BadgeCheck, Scale, ShoppingBag, Star } from "lucide-react";
import { CartBar } from "@/components/cart/cart-bar";
import { CatalogError } from "@/components/catalog-error";
import { ProductActionBar } from "@/components/product-action-bar";
import { ApiError, formatPaise, getProduct, type ProductDetailDto } from "@/lib/api";

export default async function ProductPage({
  params,
}: PageProps<"/product/[slug]">) {
  const { slug } = await params;
  let product: ProductDetailDto;
  try {
    product = await getProduct(slug);
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) notFound();
    return (
      <main className="mx-auto min-h-screen w-full max-w-md px-4 pt-6">
        <BackLink href="/" label="Back to Limely" />
        <div className="mt-5">
          <CatalogError
            message={
              error instanceof Error ? error.message : "Product is unavailable."
            }
          />
        </div>
      </main>
    );
  }

  const hasDiscount =
    product.mrpPaise !== null && product.mrpPaise > product.pricePaise;
  const percentOff = hasDiscount
    ? Math.round(
        ((product.mrpPaise! - product.pricePaise) / product.mrpPaise!) * 100,
      )
    : 0;

  return (
    <main className="mx-auto min-h-screen w-full max-w-md px-4 pb-48 pt-5 sm:px-5">
      <header className="flex items-center justify-between gap-3">
        <BackLink
          href={`/category/${product.category.slug}`}
          label={`Back to ${product.category.name}`}
        />
        <Link
          href="/cart"
          aria-label="View cart"
          className="flex size-11 items-center justify-center rounded-full border border-line bg-white text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        >
          <ShoppingBag size={19} aria-hidden="true" />
        </Link>
      </header>

      <div className="relative mt-4 flex aspect-square items-center justify-center overflow-hidden rounded-[28px] bg-lime-tint">
        {product.imageUrl ? (
          <Image
            src={product.imageUrl}
            alt={product.name}
            fill
            sizes="(max-width: 448px) 100vw, 448px"
            unoptimized
            priority
            className="object-cover"
          />
        ) : (
          <span
            aria-hidden="true"
            className="font-heading text-8xl font-semibold text-ink/25"
          >
            {product.name.slice(0, 1)}
          </span>
        )}
        {hasDiscount && (
          <span className="absolute left-4 top-4 rounded-full bg-ink px-3 py-1 text-xs font-bold text-lime">
            {percentOff}% off
          </span>
        )}
      </div>

      <section className="mt-5" aria-labelledby="product-title">
        <p className="flex items-center gap-1.5 text-xs font-semibold text-success">
          {product.seller.verified && (
            <BadgeCheck size={15} aria-hidden="true" />
          )}
          <span>
            {product.seller.verified ? "Verified seller · " : "Sold by "}
            {product.seller.name}
          </span>
        </p>
        <h1
          id="product-title"
          className="mt-2 font-heading text-[26px] font-bold leading-tight tracking-[-0.03em] text-ink"
        >
          {product.name}
        </h1>

        <div className="mt-3 flex flex-wrap items-baseline gap-x-2 gap-y-1">
          <p className="text-2xl font-bold text-ink">
            {formatPaise(product.pricePaise)}
          </p>
          {hasDiscount && (
            <>
              <p className="text-sm text-muted line-through">
                <span className="sr-only">MRP </span>
                {formatPaise(product.mrpPaise!)}
              </p>
              <p className="text-sm font-bold text-success">
                {percentOff}% off
              </p>
            </>
          )}
        </div>
        <p className="mt-0.5 text-xs text-muted">Inclusive of all taxes</p>

        <ul className="mt-4 flex flex-wrap gap-2" aria-label="Product facts">
          <li className="inline-flex min-h-9 items-center gap-1.5 rounded-full border border-line bg-white px-3 text-sm font-semibold text-ink">
            <Star
              size={15}
              className="fill-current text-success"
              aria-hidden="true"
            />
            {Number(product.rating).toFixed(1)}
            <span className="font-normal text-muted">
              ({product.ratingCount.toLocaleString("en-IN")}{" "}
              {product.ratingCount === 1 ? "rating" : "ratings"})
            </span>
          </li>
          <li className="inline-flex min-h-9 items-center gap-1.5 rounded-full border border-line bg-white px-3 text-sm font-semibold text-ink">
            <Scale size={15} className="text-success" aria-hidden="true" />
            {product.unitLabel}
          </li>
          {product.stockQty > 0 && product.stockQty <= 5 && (
            <li className="inline-flex min-h-9 items-center rounded-full bg-lime-tint px-3 text-sm font-semibold text-ink">
              Only {product.stockQty} left
            </li>
          )}
        </ul>

        <h2 className="mt-6 font-heading text-base font-bold text-ink">
          About this product
        </h2>
        <p className="mt-2 text-sm leading-6 text-muted">
          {product.description}
        </p>
      </section>

      <CartBar offset="action" />
      <ProductActionBar
        slug={product.slug}
        name={product.name}
        pricePaise={product.pricePaise}
        stockQty={product.stockQty}
      />
    </main>
  );
}

function BackLink({ href, label }: { href: string; label: string }) {
  return (
    <Link
      href={href}
      aria-label={label}
      className="flex size-11 items-center justify-center rounded-full border border-line bg-white text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
    >
      <ArrowLeft size={19} aria-hidden="true" />
    </Link>
  );
}
