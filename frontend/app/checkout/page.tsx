import { RequireSignIn } from "@/components/auth/require-sign-in";
import { ComingSoon } from "@/components/coming-soon";

export default function CheckoutPage() {
  return (
    <RequireSignIn next="/checkout">
      <ComingSoon
        title="Checkout is coming soon."
        description="Payments aren’t live yet. Your cart is saved to your account for when they are."
      />
    </RequireSignIn>
  );
}
