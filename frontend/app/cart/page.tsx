import type { Metadata } from "next";
import { CartView } from "@/components/cart/cart-view";

export const metadata: Metadata = {
  title: "Your cart | Limely",
};

export default function CartPage() {
  return <CartView />;
}
