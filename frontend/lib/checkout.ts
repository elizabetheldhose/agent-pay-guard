// Paying for your own cart. The backend does the real work (one payment per checkout attempt, the exactly-once
// executor); this file only talks to it and turns a payment's execution state into what the page shows.

import type { Cart } from "./cart";
import { TrustRequestError, type ExecutionState } from "./trust";

/** The one delivery address of the public demo. The cart and checkout pages both show it. */
export const DEMO_ADDRESS = {
  label: "Home",
  line: "Indiranagar, Bengaluru",
  eta: "12 min",
} as const;

/** A reason the backend will not take a payment right now. */
export interface CheckoutBlocker {
  /** payment_in_progress | assistant_task_active */
  code: string;
  message: string;
  /** Who started the unresolved payment; null when the blocker is an assistant task. */
  payer: "USER" | "AGENT" | null;
  paymentId: string | null;
  executionState: ExecutionState | null;
}

export interface CheckoutPreview {
  cart: Cart;
  blocker: CheckoutBlocker | null;
}

export interface CheckoutPayment {
  paymentId: string;
  payer: "USER" | "AGENT";
  amountPaise: number;
  executionState: ExecutionState;
  createdAt: string;
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api${path}`, {
      ...init,
      credentials: "same-origin",
      cache: "no-store",
      headers: {
        Accept: "application/json",
        ...(init?.body ? { "Content-Type": "application/json" } : {}),
        ...init?.headers,
      },
    });
  } catch {
    throw new TrustRequestError(0, "We couldn’t reach Limely. Check your connection and try again.");
  }
  if (!response.ok) {
    let message = "Something went wrong. Please try again.";
    let code: string | undefined;
    try {
      const problem = (await response.json()) as Record<string, unknown>;
      if (typeof problem.detail === "string") message = problem.detail;
      if (typeof problem.code === "string") code = problem.code;
    } catch {
      // Keep the generic message when the body is not problem+json.
    }
    throw new TrustRequestError(response.status, message, code);
  }
  return response.json() as Promise<T>;
}

export const getCheckoutPreview = () => request<CheckoutPreview>("/checkout");

export const getCheckoutPayment = (id: string) =>
  request<CheckoutPayment>(`/checkout/payments/${encodeURIComponent(id)}`);

/** One call per checkout attempt: the same `key` can be sent again and never pays twice. */
export const startCheckout = (key: string, expectedTotalPaise: number) =>
  request<CheckoutPayment>("/checkout", {
    method: "POST",
    headers: { "Idempotency-Key": key },
    body: JSON.stringify({ expectedTotalPaise }),
  });

// ---- What the page shows ---------------------------------------------------------------------

export type CheckoutPhase =
  /** Pay was pressed; the backend is paying. */
  | "paying"
  /** No answer yet (UNKNOWN): we are asking again. Never offer a second Pay. */
  | "confirming"
  /** The backend gave up asking; a person has to settle it. Never offer a second Pay. */
  | "review"
  | "succeeded"
  | "failed";

export function checkoutPhase(state: ExecutionState): CheckoutPhase {
  switch (state) {
    case "PENDING":
    case "EXECUTING":
      return "paying";
    case "UNKNOWN":
      return "confirming";
    case "MANUAL_REVIEW":
      return "review";
    case "SUCCEEDED":
      return "succeeded";
    case "FAILED":
    case "CANCELLED":
      return "failed";
  }
}

/** True while the payment can still change, so the page keeps polling. */
export const isSettled = (phase: CheckoutPhase) => phase === "succeeded" || phase === "failed";

/** How long to wait before asking again: quick at first, then calmer while the bank is slow. */
export function pollDelayMs(attempt: number): number {
  if (attempt < 10) return 1000;
  if (attempt < 30) return 3000;
  return 8000;
}

// ---- One key per checkout attempt ------------------------------------------------------------

const KEY_STORAGE = "limely.checkout.key";
const PAYMENT_STORAGE = "limely.checkout.payment";

function storage(): Storage | null {
  try {
    return typeof window === "undefined" ? null : window.sessionStorage;
  } catch {
    return null;
  }
}

/**
 * The idempotency key of the checkout attempt in progress. It survives a refresh (sessionStorage) so a refresh
 * or a second click can never start a second payment; it is replaced only after the attempt ended in FAILED.
 */
export function checkoutKey(): string {
  const store = storage();
  try {
    const stored = store?.getItem(KEY_STORAGE);
    if (stored) return stored;
  } catch {
    // Fall through to a fresh key.
  }
  const key = crypto.randomUUID();
  try {
    store?.setItem(KEY_STORAGE, key);
  } catch {
    // Without storage the key lives only for this page view, which still covers a double click.
  }
  return key;
}

/** The payment this attempt created, remembered so a refresh goes back to polling it. */
export function rememberPayment(paymentId: string): void {
  try {
    storage()?.setItem(PAYMENT_STORAGE, paymentId);
  } catch {
    // Not remembering only means a refresh asks the backend (the blocker) instead.
  }
}

export function rememberedPayment(): string | null {
  try {
    return storage()?.getItem(PAYMENT_STORAGE) ?? null;
  } catch {
    return null;
  }
}

/** Ends the attempt: the next Pay is a new checkout attempt with a new key. */
export function endCheckoutAttempt(): void {
  try {
    storage()?.removeItem(KEY_STORAGE);
    storage()?.removeItem(PAYMENT_STORAGE);
  } catch {
    // Nothing to clear.
  }
}
