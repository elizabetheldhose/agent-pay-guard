import Link from "next/link";

export default function CategoryNotFound() {
  return (
    <main className="mx-auto flex min-h-screen w-full max-w-md flex-col items-center justify-center px-6 text-center">
      <span className="rounded-full bg-lime px-4 py-2 text-sm font-bold text-ink">
        404 · Not found
      </span>
      <h1 className="mt-5 font-heading text-2xl font-bold text-ink">
        We can’t find that aisle.
      </h1>
      <p className="mt-2 text-sm text-muted">
        This category may have moved or is not available right now.
      </p>
      <Link
        href="/"
        className="mt-6 inline-flex min-h-11 items-center rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
      >
        Back to Limely
      </Link>
    </main>
  );
}
