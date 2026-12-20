import type { Metadata } from "next";
import Link from "next/link";
import { ArrowLeft } from "lucide-react";
import { AccountPanel } from "@/components/auth/account-panel";
import { StoreNavigation } from "@/components/store-navigation";
import { LimitsDashboard } from "@/components/trust/limits-dashboard";

export const metadata: Metadata = {
  title: "Limits and account | Limely",
};

export default function LimitsPage() {
  return (
    <main className="mx-auto flex min-h-screen w-full max-w-md flex-col gap-4 px-5 pb-[calc(8rem+env(safe-area-inset-bottom))] pt-6">
      <Link
        href="/"
        className="inline-flex min-h-11 items-center gap-2 text-sm font-semibold text-success focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success"
      >
        <ArrowLeft size={17} aria-hidden="true" /> Back to shop
      </Link>
      <h1 className="sr-only">Limits and account</h1>
      <LimitsDashboard />
      <AccountPanel />
      <StoreNavigation />
    </main>
  );
}
