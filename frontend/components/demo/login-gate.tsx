"use client";

import { PhoneForm } from "@/components/auth/phone-form";
import { DemoLogin } from "@/components/demo/demo-login";
import { useDemo } from "@/components/demo/demo-provider";

/** On the hosted demo the login page offers only "Try the demo"; elsewhere it is the phone form. */
export function LoginGate() {
  const demo = useDemo();
  if (demo === null) return <div className="h-80" aria-hidden="true" />;
  return demo.demo ? <DemoLogin /> : <PhoneForm />;
}
