"use client";

import { useDemo } from "@/components/demo/demo-provider";

/** Shown on every page of the hosted demo, and nowhere else. */
export function DemoBanner() {
  const demo = useDemo();
  if (!demo?.demo) return null;
  return (
    <p
      role="note"
      className="bg-ink px-4 py-2 text-center text-xs font-semibold leading-5 text-lime"
    >
      Demo store — no real money, data deleted after 24 hours.
    </p>
  );
}
