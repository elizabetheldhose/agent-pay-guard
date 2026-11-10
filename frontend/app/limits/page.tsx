import type { Metadata } from "next";
import Link from "next/link";
import { ArrowLeft } from "lucide-react";
import { AccountPanel } from "@/components/auth/account-panel";
import { StoreNavigation } from "@/components/store-navigation";

export const metadata: Metadata = {
  title: "Limits and account | Limely",
};

export default function LimitsPage() {
  return (
    <main className="mx-auto flex min-h-screen w-full max-w-md flex-col gap-4 px-5 pb-28 pt-6">
      <Link
        href="/"
        className="inline-flex min-h-11 items-center gap-2 text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
      >
        <ArrowLeft size={17} aria-hidden="true" /> Back to shop
      </Link>
      <h1 className="sr-only">Limits and account</h1>
      <AccountPanel />
      <section className="rounded-[28px] border border-line bg-white p-6">
        <p className="text-xs font-bold uppercase tracking-[0.13em] text-success">Limits</p>
        <h2 className="mt-3 font-heading text-2xl font-bold tracking-tight text-ink">
          Your limits, your say.
        </h2>
        <p className="mt-2 text-sm leading-6 text-muted">
          InstantTrust shopping authorizations will be available here soon.
        </p>
      </section>
      <StoreNavigation />
    </main>
  );
}
