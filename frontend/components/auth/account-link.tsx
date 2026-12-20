"use client";

import Link from "next/link";
import { UserRound } from "lucide-react";
import { useAuth } from "@/components/auth/auth-provider";
import { useDemo } from "@/components/demo/demo-provider";

/**
 * The header profile icon. Signed in: the account and limits page. Otherwise: sign-in, which on the hosted
 * demo is "Try the demo" and leads on to the assistant.
 */
export function AccountLink() {
  const { status } = useAuth();
  const demo = useDemo();

  let href = "/login";
  let label = "Sign in";
  if (status === "signedIn") {
    href = "/limits";
    label = "Account and limits";
  } else if (demo?.demo) {
    label = "Try the demo";
  }

  return (
    <Link
      href={href}
      aria-label={label}
      className="flex size-11 items-center justify-center rounded-full border border-line bg-white text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
    >
      <UserRound size={20} aria-hidden="true" />
    </Link>
  );
}
