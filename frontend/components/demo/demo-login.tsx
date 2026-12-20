"use client";

import { useState } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { Sparkles } from "lucide-react";
import { useAuth } from "@/components/auth/auth-provider";
import { BackLink, ErrorMessage, primaryButtonClass } from "@/components/auth/auth-ui";
import { useCart } from "@/components/cart/cart-provider";
import { AuthRequestError, safeNext } from "@/lib/auth";
import { startDemo } from "@/lib/demo";

/** The only way in on the hosted demo: no phone number, no code. Lands on the assistant unless sent from elsewhere. */
export function DemoLogin() {
  const router = useRouter();
  const next = safeNext(useSearchParams().get("next"), "/assistant");
  const { setUser } = useAuth();
  const { reload: reloadCart } = useCart();
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  async function start() {
    setError(null);
    setSubmitting(true);
    try {
      const user = await startDemo();
      setUser(user);
      await reloadCart();
      router.replace(next);
    } catch (failure) {
      setError(messageFor(failure));
      setSubmitting(false);
    }
  }

  return (
    <div className="flex flex-1 flex-col">
      <BackLink href="/welcome" label="Back" />
      <h1 className="mt-8 font-heading text-[28px] font-bold leading-tight tracking-tight text-ink">
        Try the demo
      </h1>
      <p className="mt-2 text-base leading-7 text-muted">
        You’ll get a ready-made shopper account with a shopping assistant, spending limits and a past
        order. No phone number or sign-up needed.
      </p>
      <p className="mt-4 flex gap-3 rounded-2xl bg-lime-tint p-4 text-sm leading-6 text-ink">
        <Sparkles size={20} className="mt-0.5 shrink-0 text-success" aria-hidden="true" />
        <span>
          No real money moves, and everything you do here is deleted after 24 hours.
        </span>
      </p>
      {error && <ErrorMessage id="demo-error">{error}</ErrorMessage>}
      <div className="mt-auto pt-10">
        <button type="button" onClick={start} disabled={submitting} className={primaryButtonClass}>
          {submitting ? "Setting up your demo…" : "Try the demo"}
        </button>
      </div>
    </div>
  );
}

function messageFor(failure: unknown): string {
  if (failure instanceof AuthRequestError) {
    if (failure.status === 0) return failure.message;
    // The server's own wording is plain English for the limits and the daily cap.
    if (failure.status === 429 || failure.status === 503) return failure.message;
  }
  return "We couldn’t set up the demo right now. Please try again.";
}
