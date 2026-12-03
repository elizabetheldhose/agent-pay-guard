"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { useDemo } from "@/components/demo/demo-provider";

/** Pages that exist only for phone sign-in (entering a code) send a demo visitor back to the login page. */
export function PhoneSignInOnly({ children }: { children: React.ReactNode }) {
  const demo = useDemo();
  const router = useRouter();

  useEffect(() => {
    if (demo?.demo) router.replace("/login");
  }, [demo, router]);

  if (demo === null || demo.demo) return <div className="h-80" aria-hidden="true" />;
  return <>{children}</>;
}
