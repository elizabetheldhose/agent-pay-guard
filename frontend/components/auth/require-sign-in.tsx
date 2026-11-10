"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { useAuth } from "@/components/auth/auth-provider";
import { loginHref } from "@/lib/auth";

/** Sends guests to sign-in and back to `next`. The backend enforces access on its own; this is UX. */
export function RequireSignIn({ next, children }: { next: string; children: React.ReactNode }) {
  const { status } = useAuth();
  const router = useRouter();

  useEffect(() => {
    if (status === "guest") router.replace(loginHref(next));
  }, [status, next, router]);

  if (status !== "signedIn") {
    return <div className="min-h-screen" aria-busy="true" />;
  }
  return <>{children}</>;
}
