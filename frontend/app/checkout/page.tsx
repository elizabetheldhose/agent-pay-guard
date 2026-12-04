import type { Metadata } from "next";
import { RequireSignIn } from "@/components/auth/require-sign-in";
import { CheckoutView } from "@/components/checkout/checkout-view";

export const metadata: Metadata = {
  title: "Checkout | Limely",
};

export default function CheckoutPage() {
  return (
    <RequireSignIn next="/checkout">
      <CheckoutView />
    </RequireSignIn>
  );
}
