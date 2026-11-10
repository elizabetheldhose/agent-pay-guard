import type { Metadata } from "next";
import { Suspense } from "react";
import { AuthPage } from "@/components/auth/auth-ui";
import { ProfileForm } from "@/components/auth/profile-form";

export const metadata: Metadata = {
  title: "Almost done | Limely",
};

export default function OnboardingProfilePage() {
  return (
    <AuthPage>
      <Suspense fallback={<div className="h-80" aria-hidden="true" />}>
        <ProfileForm />
      </Suspense>
    </AuthPage>
  );
}
