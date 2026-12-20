import Link from "next/link";
import { Suspense } from "react";
import { ArrowLeft } from "lucide-react";
import { CartBar } from "@/components/cart/cart-bar";
import { CatalogError } from "@/components/catalog-error";
import { ProductCard } from "@/components/product-card";
import { SearchBox } from "@/components/search/search-box";
import { StoreNavigation } from "@/components/store-navigation";
import { getProducts } from "@/lib/api";
import {
  MAX_QUERY_LENGTH,
  MIN_QUERY_LENGTH,
  searchPageUrl,
} from "@/lib/search";

const PAGE_SIZE = 20;

export default function SearchPage(props: PageProps<"/search">) {
  return (
    <main className="mx-auto min-h-screen w-full max-w-md px-4 pb-[calc(13rem+env(safe-area-inset-bottom))] pt-5 sm:px-5">
      {/* searchParams is runtime data, so everything that reads it streams in behind the Suspense. */}
      <Suspense
        fallback={
          <>
            <Header />
            <SearchBox className="mt-4" />
            <p className="mt-5 text-sm text-muted">Searching…</p>
          </>
        }
      >
        <SearchResults searchParams={props.searchParams} />
      </Suspense>
      <CartBar />
      <StoreNavigation />
    </main>
  );
}

function first(value: string | string[] | undefined): string {
  return (Array.isArray(value) ? value[0] : value) ?? "";
}

async function SearchResults({
  searchParams,
}: Pick<PageProps<"/search">, "searchParams">) {
  const params = await searchParams;
  const query = first(params.q).trim();
  const page = Math.max(0, Number.parseInt(first(params.page), 10) || 0);

  return (
    <>
      <Header />
      <SearchBox initialQuery={query} className="mt-4" />
      <Results query={query} page={page} />
    </>
  );
}

async function Results({ query, page }: { query: string; page: number }) {
  if (query.length === 0) {
    return <Notice>Search for fruits, milk, snacks and more.</Notice>;
  }
  if (query.length < MIN_QUERY_LENGTH) {
    return (
      <Notice>Type at least {MIN_QUERY_LENGTH} characters to search.</Notice>
    );
  }
  if (query.length > MAX_QUERY_LENGTH) {
    return (
      <Notice>Searches can be up to {MAX_QUERY_LENGTH} characters long.</Notice>
    );
  }

  let result;
  try {
    result = await getProducts({ q: query, page, size: PAGE_SIZE });
  } catch (error) {
    return (
      <div className="mt-5">
        <CatalogError
          message={
            error instanceof Error ? error.message : "Search is unavailable."
          }
        />
      </div>
    );
  }

  if (result.totalElements === 0) {
    return <Notice>No results for “{query}”.</Notice>;
  }
  if (result.content.length === 0) {
    // A page number past the end, for example from an old link.
    return (
      <Notice>
        There are no more results for “{query}”.{" "}
        <Link
          href={searchPageUrl(query)}
          className="font-semibold text-success underline underline-offset-4"
        >
          Back to the first page
        </Link>
      </Notice>
    );
  }

  const pageLink = (target: number) =>
    target === 0 ? searchPageUrl(query) : `${searchPageUrl(query)}&page=${target}`;

  return (
    <>
      <p className="mt-5 text-sm text-muted">
        {result.totalElements}{" "}
        {result.totalElements === 1 ? "result" : "results"} for “{query}”
      </p>
      <section
        aria-label={`Results for ${query}`}
        className="mt-3 grid grid-cols-2 gap-3"
      >
        {result.content.map((product) => (
          <ProductCard key={product.id} product={product} layout="grid" />
        ))}
      </section>
      {result.totalPages > 1 ? (
        <nav
          aria-label="Search result pages"
          className="mt-5 flex items-center justify-between text-sm font-semibold"
        >
          {result.first ? (
            <span />
          ) : (
            <Link
              href={pageLink(result.page - 1)}
              className="inline-flex min-h-11 items-center text-success underline underline-offset-4"
            >
              Previous
            </Link>
          )}
          <span className="text-muted">
            Page {result.page + 1} of {result.totalPages}
          </span>
          {result.last ? (
            <span />
          ) : (
            <Link
              href={pageLink(result.page + 1)}
              className="inline-flex min-h-11 items-center text-success underline underline-offset-4"
            >
              Next
            </Link>
          )}
        </nav>
      ) : null}
    </>
  );
}

function Header() {
  return (
    <header className="flex items-center gap-3">
      <Link
        href="/"
        aria-label="Back to home"
        className="flex size-11 items-center justify-center rounded-full border border-line bg-white text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
      >
        <ArrowLeft size={19} aria-hidden="true" />
      </Link>
      <h1 className="font-heading text-xl font-bold text-ink">Search</h1>
    </header>
  );
}

function Notice({ children }: { children: React.ReactNode }) {
  return (
    <p className="mt-5 rounded-2xl border border-line bg-white p-5 text-sm text-muted">
      {children}
    </p>
  );
}
