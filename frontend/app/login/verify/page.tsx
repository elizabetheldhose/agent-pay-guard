import type { Metadata } from "next";
import { Suspense } from "react";
import { AuthPage } from "@/components/auth/auth-ui";
import { PhoneSignInOnly } from "@/components/demo/demo-only-redirect";
import { VerifyForm } from "@/components/auth/verify-form";

export const metadata: Metadata = {
  title: "Enter the code | Limely",
};

export default function VerifyPage() {
  return (
    <AuthPage>
      {/* The phone being verified lives in sessionStorage, so this renders only in the browser. */}
      <Suspense fallback={<div className="h-80" aria-hidden="true" />}>
        <PhoneSignInOnly><VerifyForm /></PhoneSignInOnly>
      </Suspense>
    </AuthPage>
  );
}
