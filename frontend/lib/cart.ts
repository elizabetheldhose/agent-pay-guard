// Browser-side cart API. Requests go to the same-origin /api rewrite so the HttpOnly
// limely_sid cookie is sent and set automatically. All money values are integer paise.

export interface CartLine {
  slug: string;
  name: string;
  unitLabel: string;
  imageUrl: string | null;
  quantity: number;
  unitPricePaise: number;
  priceAtAddPaise: number;
  priceChanged: boolean;
  lineTotalPaise: number;
  mrpPaise: number | null;
  maxQuantity: number;
  available: boolean;
}

export interface CartBill {
  itemTotalPaise: number;
  mrpTotalPaise: number;
  deliveryFeePaise: number;
  freeDelivery: boolean;
  freeDeliveryShortfallPaise: number;
  handlingFeePaise: number;
  toPayPaise: number;
  savingsPaise: number;
}

export interface Cart {
  lines: CartLine[];
  bill: CartBill;
  itemCount: number;
  version: number;
}

export class CartRequestError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
    this.name = "CartRequestError";
  }

  get isConflict(): boolean {
    return this.status === 409;
  }
}

async function cartRequest(path: string, init?: RequestInit): Promise<Cart> {
  const response = await fetch(`/api/cart${path}`, {
    ...init,
    credentials: "same-origin",
    cache: "no-store",
    headers: {
      Accept: "application/json",
      ...(init?.body ? { "Content-Type": "application/json" } : {}),
    },
  });

  if (!response.ok) {
    let message = `Cart request failed (${response.status}).`;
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
      // Keep the status-based message when the body is not problem+json.
    }
    throw new CartRequestError(response.status, message);
  }
  return response.json() as Promise<Cart>;
}

export function fetchCart(): Promise<Cart> {
  return cartRequest("");
}

export function addToCart(productSlug: string, quantity = 1): Promise<Cart> {
  return cartRequest("/items", {
    method: "POST",
    body: JSON.stringify({ productSlug, quantity }),
  });
}

export function setCartQuantity(
  productSlug: string,
  quantity: number,
  expectedVersion: number,
): Promise<Cart> {
  return cartRequest(`/items/${encodeURIComponent(productSlug)}`, {
    method: "PATCH",
    body: JSON.stringify({ quantity, expectedVersion }),
  });
}

export function removeFromCart(
  productSlug: string,
  expectedVersion: number,
): Promise<Cart> {
  const query = new URLSearchParams({
    expectedVersion: String(expectedVersion),
  });
  return cartRequest(
    `/items/${encodeURIComponent(productSlug)}?${query.toString()}`,
    { method: "DELETE" },
  );
}
