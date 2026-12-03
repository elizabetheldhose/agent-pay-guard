// The Orders page: every paid order of the signed-in user, whether they or an agent (Limely Assistant) paid.

import imageVersions from "./image-versions.json";
import { TrustRequestError } from "./trust";

/** The label the backend gives orders paid by the built-in assistant. */
export const ASSISTANT_LABEL = "Limely Assistant";

/** A product's picture by slug, or null when the product has no processed image (so no 404 is requested). */
export function productImageForSlug(slug: string): string | null {
  return (imageVersions as Record<string, string>)[slug] ? `/products/${slug}.webp` : null;
}

export type OrderFilter = "all" | "agents" | "me";

export const ORDER_FILTERS: ReadonlyArray<{ value: OrderFilter; label: string }> = [
  { value: "all", label: "All" },
  { value: "agents", label: "Agents" },
  { value: "me", label: "Me" },
];

/** Reads `?payer=` from the URL; anything unknown means All. */
export function parseOrderFilter(value: string | null | undefined): OrderFilter {
  return value === "agents" || value === "me" ? value : "all";
}

export function ordersHref(filter: OrderFilter): string {
  return filter === "all" ? "/orders" : `/orders?payer=${filter}`;
}

export interface OrderSummary {
  id: string;
  payer: "USER" | "AGENT";
  /** "You", "Limely Assistant" or the agent's name. */
  payerLabel: string;
  totalPaise: number;
  itemCount: number;
  paidAt: string;
  /** Slugs of the first few items, for thumbnails. Optional: the backend does not send it yet. */
  previewSlugs?: string[];
}

export interface OrderPage {
  orders: OrderSummary[];
  /** The cursor for "Load more"; null on the last page. */
  nextBefore: string | null;
}

export interface OrderLine {
  slug: string;
  name: string;
  quantity: number;
  unitPricePaise: number;
  lineTotalPaise: number;
}

export interface OrderLedgerEntry {
  seq: number;
  type: string;
  createdAt: string;
  hash: string;
}

export interface OrderDetail {
  id: string;
  payer: "USER" | "AGENT";
  payerLabel: string;
  status: "PAID";
  placedAt: string;
  paidAt: string;
  lines: OrderLine[];
  itemTotalPaise: number;
  deliveryFeePaise: number;
  handlingFeePaise: number;
  totalPaise: number;
  ledger: OrderLedgerEntry[];
}

export const PAGE_SIZE = 20;

export function ordersQuery(filter: OrderFilter, before: string | null): string {
  const query = new URLSearchParams({ payer: filter, limit: String(PAGE_SIZE) });
  if (before) query.set("before", before);
  return `/api/orders?${query.toString()}`;
}

async function get<T>(path: string): Promise<T> {
  let response: Response;
  try {
    response = await fetch(path, {
      credentials: "same-origin",
      cache: "no-store",
      headers: { Accept: "application/json" },
    });
  } catch {
    throw new TrustRequestError(0, "We couldn’t reach Limely. Check your connection and try again.");
  }
  if (!response.ok) {
    throw new TrustRequestError(
      response.status,
      response.status === 404 ? "We couldn’t find that order." : "Something went wrong. Please try again.",
    );
  }
  return response.json() as Promise<T>;
}

export const listOrders = (filter: OrderFilter, before: string | null = null) =>
  get<OrderPage>(ordersQuery(filter, before));

export const getOrder = (id: string) => get<OrderDetail>(`/api/orders/${encodeURIComponent(id)}`);
