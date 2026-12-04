import type { Metadata } from "next";
import { Suspense } from "react";
import { RequireSignIn } from "@/components/auth/require-sign-in";
import { OrderDetailView } from "@/components/orders/order-detail-view";

export const metadata: Metadata = {
  title: "Order | Limely",
};

export default function OrderPage() {
  return (
    <RequireSignIn next="/orders">
      <Suspense fallback={<div className="min-h-screen" aria-busy="true" />}>
        <OrderDetailView />
      </Suspense>
    </RequireSignIn>
  );
}
