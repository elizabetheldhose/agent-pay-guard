import type { Metadata } from "next";
import { Suspense } from "react";
import { PhoneForm } from "@/components/auth/phone-form";
import { AuthPage } from "@/components/auth/auth-ui";

export const metadata: Metadata = {
  title: "Sign in | Limely",
};

export default function LoginPage() {
  return (
    <AuthPage>
      {/* PhoneForm reads ?next=, which is only known in the browser for a prerendered page. */}
      <Suspense fallback={<div className="h-80" aria-hidden="true" />}>
        <PhoneForm />
      </Suspense>
    </AuthPage>
  );
}
