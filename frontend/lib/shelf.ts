// Browser-side product lists for the home page "Your picks" tabs. Requests go to the same-origin
// /api rewrite so the HttpOnly session cookie travels with them. Server-rendered catalog calls live
// in lib/api.ts; these run in the browser, after a click, and can be cancelled with an AbortSignal.

import type { ProductListDto, ProductPageDto } from "@/lib/api";

const PAGE_SIZE = 8;

export class ShelfRequestError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
    this.name = "ShelfRequestError";
  }
}

async function getJson<T>(path: string, signal: AbortSignal): Promise<T> {
  let response: Response;
  try {
    response = await fetch(path, {
      signal,
      credentials: "same-origin",
      cache: "no-store",
      headers: { Accept: "application/json" },
    });
  } catch (error) {
    // A cancelled request is not a failure: let the caller see the abort and ignore it.
    if (signal.aborted) throw error;
    throw new ShelfRequestError(
      0,
      "We couldn’t reach Limely. Check your connection and try again.",
    );
  }

  if (!response.ok) {
    let message = "Couldn’t load these products. Please try again.";
    try {
      const problem: unknown = await response.json();
      if (
        problem &&
        typeof problem === "object" &&
        "detail" in problem &&
        typeof problem.detail === "string"
      ) {
        message = problem.detail;
      }
    } catch {
      // Keep the generic message when the body is not problem+json.
    }
    throw new ShelfRequestError(response.status, message);
  }
  return response.json() as Promise<T>;
}

/** Biggest percent off first; the backend only returns active, in-stock, discounted products. */
export async function fetchBestPrices(
  signal: AbortSignal,
): Promise<ProductListDto[]> {
  const page = await getJson<ProductPageDto>(
    `/api/products?sort=discount&page=0&size=${PAGE_SIZE}`,
    signal,
  );
  return page.content;
}

/** What the signed-in shopper bought before, most recent first. The backend reads the user from the session. */
export function fetchOrderAgain(signal: AbortSignal): Promise<ProductListDto[]> {
  return getJson<ProductListDto[]>(`/api/me/reorder?limit=${PAGE_SIZE}`, signal);
}
