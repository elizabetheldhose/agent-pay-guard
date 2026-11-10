"use client";

import Link from "next/link";
import { Sparkles } from "lucide-react";
import { useCartBarVisible } from "@/components/cart/cart-bar";

/** "Ask Limely" floating button; moves up when the cart bar is showing so they never overlap. */
export function AssistantFab() {
  const lifted = useCartBarVisible();
  return (
    <Link
      href="/assistant"
      aria-label="Try the Limely assistant"
      className={`fixed ${lifted ? "bottom-[152px]" : "bottom-[88px]"} right-4 z-10 flex min-h-12 items-center gap-2 rounded-full bg-ink px-4 text-sm font-semibold text-white shadow-lg transition-[bottom,transform] hover:scale-[1.03] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink sm:right-[calc(50%-208px)]`}
    >
      <Sparkles size={17} aria-hidden="true" /> Ask Limely
    </Link>
  );
}
