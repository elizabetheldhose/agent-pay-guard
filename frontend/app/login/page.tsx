import type { Metadata } from "next";
import { Suspense } from "react";
import { LoginGate } from "@/components/demo/login-gate";
import { AuthPage } from "@/components/auth/auth-ui";

export const metadata: Metadata = {
  title: "Sign in | Limely",
};

export default function LoginPage() {
  return (
    <AuthPage>
      {/* The login form reads ?next=, which is only known in the browser for a prerendered page. */}
      <Suspense fallback={<div className="h-80" aria-hidden="true" />}>
        <LoginGate />
      </Suspense>
    </AuthPage>
  );
}
