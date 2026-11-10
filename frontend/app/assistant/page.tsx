import Link from "next/link";
import { ArrowLeft, Sparkles } from "lucide-react";

export default function AssistantPage() {
  return (
    <main className="mx-auto flex min-h-screen w-full max-w-md flex-col px-5 py-6">
      <Link
        href="/"
        className="inline-flex min-h-11 items-center gap-2 text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
      >
        <ArrowLeft size={17} aria-hidden="true" /> Back to shop
      </Link>
      <section className="my-auto rounded-[28px] bg-lime p-6 text-ink">
        <div className="flex size-12 items-center justify-center rounded-2xl bg-ink text-lime">
          <Sparkles size={23} aria-hidden="true" />
        </div>
        <h1 className="mt-5 font-heading text-3xl font-bold tracking-tight text-ink">
          Your shopping assistant is on the way.
        </h1>
        <p className="mt-3 text-sm leading-6 text-ink">
          Soon, Limely can help build your basket. InstantTrust will keep every
          agent purchase within your authorization limits.
        </p>
        <p className="mt-6 text-xs font-semibold uppercase tracking-wide text-ink/75">
          Catalog preview · assistant coming soon
        </p>
      </section>
    </main>
  );
}
