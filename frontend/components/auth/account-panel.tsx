"use client";

import { useState } from "react";
import Link from "next/link";
import { LogOut, UserRound } from "lucide-react";
import { useAuth } from "@/components/auth/auth-provider";
import { useCart } from "@/components/cart/cart-provider";
import { loginHref } from "@/lib/auth";

export function AccountPanel() {
  const { status, user, logout } = useAuth();
  const { reload: reloadCart } = useCart();
  const [error, setError] = useState<string | null>(null);
  const [leaving, setLeaving] = useState(false);

  async function signOut() {
    setError(null);
    setLeaving(true);
    try {
      await logout();
      await reloadCart();
    } catch {
      setError("We couldn’t sign you out. Please try again.");
    } finally {
      setLeaving(false);
    }
  }

  return (
    <section aria-labelledby="account-heading" className="rounded-[28px] border border-line bg-white p-6">
      <h2 id="account-heading" className="flex items-center gap-2 text-xs font-bold uppercase tracking-[0.13em] text-success">
        <UserRound size={15} aria-hidden="true" /> Account
      </h2>

      {status === "loading" && <div className="mt-4 h-16 animate-pulse rounded-2xl bg-ground" aria-hidden="true" />}

      {status === "error" && (
        <p role="alert" className="mt-3 text-sm text-muted">
          We couldn’t load your account. Refresh the page to try again.
        </p>
      )}

      {status === "guest" && (
        <div className="mt-3">
          <p className="text-sm leading-6 text-muted">
            Sign in with your phone number to keep your cart on every device.
          </p>
          <Link
            href={loginHref("/limits")}
            className="mt-4 inline-flex min-h-11 items-center rounded-full bg-ink px-5 text-sm font-semibold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
          >
            Sign in
          </Link>
        </div>
      )}

      {status === "signedIn" && user && (
        <div className="mt-3">
          <dl className="space-y-2 text-sm">
            <div className="flex justify-between gap-4">
              <dt className="text-muted">Name</dt>
              <dd className="font-semibold text-ink">
                {user.name ?? (
                  <Link href="/onboarding/profile?next=%2Flimits" className="underline">
                    Add your name
                  </Link>
                )}
              </dd>
            </div>
            <div className="flex justify-between gap-4">
              <dt className="text-muted">Phone</dt>
              <dd className="font-semibold tabular-nums text-ink">{user.phoneMasked ?? "Demo account (no phone)"}</dd>
            </div>
          </dl>
          <button
            type="button"
            onClick={() => void signOut()}
            disabled={leaving}
            className="mt-5 inline-flex min-h-11 items-center gap-2 rounded-full border border-line px-5 text-sm font-semibold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:opacity-60"
          >
            <LogOut size={16} aria-hidden="true" /> {leaving ? "Signing out…" : "Log out"}
          </button>
          {error && (
            <p role="alert" className="mt-3 text-sm font-medium text-red-800">
              {error}
            </p>
          )}
        </div>
      )}
    </section>
  );
}
