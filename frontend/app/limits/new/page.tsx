import type { Metadata } from "next";
import { AuthPage } from "@/components/auth/auth-ui";
import { RequireSignIn } from "@/components/auth/require-sign-in";
import { MandateForm } from "@/components/trust/mandate-form";

export const metadata: Metadata = {
  title: "Set your limits | Limely",
};

export default function NewLimitsPage() {
  return (
    <AuthPage>
      <RequireSignIn next="/limits/new">
        <MandateForm />
      </RequireSignIn>
    </AuthPage>
  );
}
