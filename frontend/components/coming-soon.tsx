import Link from "next/link";
import { ArrowLeft } from "lucide-react";

export function ComingSoon({
  title,
  description,
}: {
  title: string;
  description: string;
}) {
  return (
    <main className="mx-auto flex min-h-screen w-full max-w-md flex-col px-5 py-6">
      <Link
        href="/"
        className="inline-flex min-h-11 items-center gap-2 text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
      >
        <ArrowLeft size={17} aria-hidden="true" /> Back to shop
      </Link>
      <section className="my-auto rounded-[28px] border border-line bg-white p-6">
        <p className="text-xs font-bold uppercase tracking-[0.13em] text-success">
          Limely
        </p>
        <h1 className="mt-3 font-heading text-3xl font-bold tracking-tight text-ink">
          {title}
        </h1>
        <p className="mt-2 text-sm leading-6 text-muted">{description}</p>
      </section>
    </main>
  );
}
