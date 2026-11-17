// Browser-side product search. Requests go to the same-origin /api rewrite, like the cart.
// The backend (GET /api/products?q=) is the source of truth for matching; this file only
// builds URLs and parses the answer.

import type { ProductListDto, ProductPageDto } from "@/lib/api";

export const MIN_QUERY_LENGTH = 2;
export const MAX_QUERY_LENGTH = 64;
export const SUGGESTION_COUNT = 6;
export const DEBOUNCE_MS = 250;

/** The results page for a query. The query is trimmed and URL-encoded. */
export function searchPageUrl(query: string): string {
  return `/search?q=${encodeURIComponent(query.trim())}`;
}

export function productPageUrl(slug: string): string {
  return `/product/${encodeURIComponent(slug)}`;
}

/** The suggestions request: the first few matches, no category filter. */
export function suggestionsUrl(query: string): string {
  const params = new URLSearchParams({
    q: query.trim(),
    size: String(SUGGESTION_COUNT),
  });
  return `/api/products?${params.toString()}`;
}

/** Fetches up to six matches. Pass a signal so a newer keystroke can drop this request. */
export async function fetchSuggestions(
  query: string,
  signal: AbortSignal,
): Promise<ProductListDto[]> {
  const response = await fetch(suggestionsUrl(query), {
    signal,
    cache: "no-store",
    headers: { Accept: "application/json" },
  });
  if (!response.ok) {
    throw new Error(`Search failed (${response.status}).`);
  }
  const page = (await response.json()) as ProductPageDto;
  return page.content;
}

/** True on Mac, iPhone and iPad, where the shortcut is Command-K instead of Ctrl-K. */
export function isApplePlatform(): boolean {
  if (typeof navigator === "undefined") return false;
  const nav = navigator as Navigator & {
    userAgentData?: { platform?: string };
  };
  const platform = nav.userAgentData?.platform || nav.platform || "";
  return /mac|iphone|ipad|ipod/i.test(platform);
}

/** What the shortcut hint should say. */
export function shortcutHint(): string {
  return isApplePlatform() ? "⌘ K" : "Ctrl K";
}
