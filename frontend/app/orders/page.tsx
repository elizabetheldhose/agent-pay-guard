import type { Metadata } from "next";
import { Suspense } from "react";
import { RequireSignIn } from "@/components/auth/require-sign-in";
import { OrdersView } from "@/components/orders/orders-view";

export const metadata: Metadata = {
  title: "Your orders | Limely",
};

export default function OrdersPage() {
  return (
    <RequireSignIn next="/orders">
      {/* The filter lives in the URL (?payer=), which is only known in the browser. */}
      <Suspense fallback={<div className="min-h-screen" aria-busy="true" />}>
        <OrdersView />
      </Suspense>
    </RequireSignIn>
  );
}
