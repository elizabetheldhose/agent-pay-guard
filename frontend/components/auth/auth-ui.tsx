import Link from "next/link";
import { ArrowLeft } from "lucide-react";

export const primaryButtonClass =
  "flex min-h-14 w-full items-center justify-center rounded-full bg-lime px-6 text-base font-bold text-ink transition-opacity focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:cursor-not-allowed disabled:opacity-50";

export const inputClass =
  "min-h-14 w-full rounded-2xl border border-line bg-white px-4 text-base text-ink placeholder:text-muted/80 focus:border-ink focus:outline-none focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink aria-[invalid=true]:border-red-700";

export function AuthPage({ children }: { children: React.ReactNode }) {
  return (
    <main className="mx-auto flex min-h-dvh w-full max-w-md flex-col bg-white px-6 pb-[max(24px,env(safe-area-inset-bottom))] pt-5">
      {children}
    </main>
  );
}

export function BackLink({ href, label }: { href: string; label: string }) {
  return (
    <Link
      href={href}
      aria-label={label}
      className="flex size-11 items-center justify-center rounded-full bg-ground text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
    >
      <ArrowLeft size={20} aria-hidden="true" />
    </Link>
  );
}

/** Announced immediately by screen readers. Render only when there is a message. */
export function ErrorMessage({ id, children }: { id?: string; children: React.ReactNode }) {
  return (
    <p id={id} role="alert" className="mt-3 text-sm font-medium text-red-800">
      {children}
    </p>
  );
}
