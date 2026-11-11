import type { Metadata } from "next";
import { RequireSignIn } from "@/components/auth/require-sign-in";
import { AssistantView } from "@/components/assistant/assistant-view";

export const metadata: Metadata = {
  title: "Limely assistant | Limely",
};

export default function AssistantPage() {
  return (
    <RequireSignIn next="/assistant">
      <AssistantView />
    </RequireSignIn>
  );
}
