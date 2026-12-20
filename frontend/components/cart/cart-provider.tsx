"use client";

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import {
  addToCart,
  CartRequestError,
  fetchCart,
  removeFromCart,
  setCartQuantity,
  type Cart,
  type CartLine,
} from "@/lib/cart";
import { pluralize } from "@/lib/plural";

type CartStatus = "loading" | "ready" | "error";

interface CartContextValue {
  cart: Cart | null;
  status: CartStatus;
  /** Short user-facing message (conflict, stock, network), cleared automatically. */
  message: string | null;
  isPending: (slug: string) => boolean;
  lineFor: (slug: string) => CartLine | undefined;
  increment: (slug: string) => Promise<void>;
  setQuantity: (slug: string, quantity: number) => Promise<void>;
  reload: () => Promise<void>;
}

const CartContext = createContext<CartContextValue | null>(null);

const MESSAGE_TIMEOUT_MS = 4000;

export function CartProvider({ children }: { children: React.ReactNode }) {
  const [cart, setCart] = useState<Cart | null>(null);
  const [status, setStatus] = useState<CartStatus>("loading");
  const [pending, setPending] = useState<ReadonlySet<string>>(new Set());
  const [message, setMessage] = useState<string | null>(null);
  const [announcement, setAnnouncement] = useState("");
  const cartRef = useRef<Cart | null>(null);
  const messageTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const applyCart = useCallback((next: Cart) => {
    const previousCount = cartRef.current?.itemCount;
    cartRef.current = next;
    setCart(next);
    setStatus("ready");
    if (previousCount !== undefined && previousCount !== next.itemCount) {
      setAnnouncement(
        next.itemCount === 0
          ? "Your cart is empty"
          : `${pluralize(next.itemCount, "item")} in cart`,
      );
    }
  }, []);

  const showMessage = useCallback((text: string) => {
    setMessage(text);
    if (messageTimer.current) clearTimeout(messageTimer.current);
    messageTimer.current = setTimeout(() => setMessage(null), MESSAGE_TIMEOUT_MS);
  }, []);

  const reload = useCallback(async () => {
    try {
      applyCart(await fetchCart());
    } catch {
      setStatus((current) => (cartRef.current ? current : "error"));
    }
  }, [applyCart]);

  useEffect(() => {
    let cancelled = false;
    fetchCart()
      .then((initial) => {
        if (!cancelled) applyCart(initial);
      })
      .catch(() => {
        if (!cancelled) setStatus("error");
      });
    return () => {
      cancelled = true;
      if (messageTimer.current) clearTimeout(messageTimer.current);
    };
  }, [applyCart]);

  const run = useCallback(
    async (slug: string, request: () => Promise<Cart>) => {
      setPending((current) => new Set(current).add(slug));
      try {
        applyCart(await request());
      } catch (error) {
        if (error instanceof CartRequestError && error.isConflict) {
          showMessage("Your cart changed elsewhere, so we refreshed it.");
          await reload();
        } else if (error instanceof CartRequestError && error.status === 422) {
          showMessage(error.message);
          await reload();
        } else {
          showMessage("Couldn’t update your cart. Please try again.");
        }
      } finally {
        setPending((current) => {
          const next = new Set(current);
          next.delete(slug);
          return next;
        });
      }
    },
    [applyCart, reload, showMessage],
  );

  const increment = useCallback(
    (slug: string) => run(slug, () => addToCart(slug, 1)),
    [run],
  );

  const setQuantity = useCallback(
    (slug: string, quantity: number) => {
      const version = cartRef.current?.version ?? 0;
      return run(slug, () =>
        quantity <= 0
          ? removeFromCart(slug, version)
          : setCartQuantity(slug, quantity, version),
      );
    },
    [run],
  );

  const value = useMemo<CartContextValue>(
    () => ({
      cart,
      status,
      message,
      isPending: (slug) => pending.has(slug),
      lineFor: (slug) => cart?.lines.find((line) => line.slug === slug),
      increment,
      setQuantity,
      reload,
    }),
    [cart, status, message, pending, increment, setQuantity, reload],
  );

  return (
    <CartContext.Provider value={value}>
      {children}
      <p aria-live="polite" aria-atomic="true" className="sr-only">
        {announcement}
      </p>
      <div
        role="status"
        aria-live="polite"
        className="pointer-events-none fixed inset-x-0 top-4 z-40 mx-auto flex w-[min(100%-32px,420px)] justify-center"
      >
        {message && (
          <p className="rounded-full bg-ink px-4 py-2.5 text-center text-sm font-semibold text-white shadow-lg">
            {message}
          </p>
        )}
      </div>
    </CartContext.Provider>
  );
}

export function useCart(): CartContextValue {
  const context = useContext(CartContext);
  if (!context) {
    throw new Error("useCart must be used inside <CartProvider>.");
  }
  return context;
}
