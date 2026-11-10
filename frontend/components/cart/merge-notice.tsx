"use client";

import { use, useEffect, useState } from "react";
import { browser } from "react-dom";
import { Combine, X } from "lucide-react";
import { CART_MERGE_KEY, type CartMerge } from "@/lib/auth";

function readMerge(): CartMerge | null {
  try {
    const raw = sessionStorage.getItem(CART_MERGE_KEY);
    if (!raw) return null;
    const value = JSON.parse(raw) as Partial<CartMerge>;
    return value.merged === true
      ? { merged: true, linesAdded: Number(value.linesAdded) || 0, linesCapped: Number(value.linesCapped) || 0 }
      : null;
  } catch {
    return null;
  }
}

/** Shown once on /cart after sign-in combined a guest cart with the account's cart. */
export function MergeNotice() {
  use(browser("The sign-in merge result is kept in sessionStorage."));
  const [merge, setMerge] = useState<CartMerge | null>(readMerge);

  useEffect(() => {
    // Show once: a reload or a later visit should not repeat it.
    try {
      sessionStorage.removeItem(CART_MERGE_KEY);
    } catch {
      // ignore
    }
  }, []);

  if (!merge) return null;
  return (
    <div
      role="status"
      className="mt-5 flex items-start gap-3 rounded-2xl border border-lime bg-lime-tint p-4 text-sm leading-6 text-ink"
    >
      <Combine size={19} className="mt-0.5 shrink-0 text-success" aria-hidden="true" />
      <div className="flex-1">
        <p className="font-bold">We combined your carts, please review.</p>
        <p className="text-muted">
          Items you added as a guest are now in your account
          {merge.linesCapped > 0
            ? ". Some quantities were lowered to what’s in stock or the per-item limit."
            : "."}
        </p>
      </div>
      <button
        type="button"
        onClick={() => setMerge(null)}
        aria-label="Dismiss"
        className="-m-2 flex size-11 shrink-0 items-center justify-center rounded-full text-muted hover:text-ink focus-visible:outline-2 focus-visible:outline-ink"
      >
        <X size={18} aria-hidden="true" />
      </button>
    </div>
  );
}
