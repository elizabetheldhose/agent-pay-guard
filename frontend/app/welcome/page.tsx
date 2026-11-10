import type { Metadata } from "next";
import Link from "next/link";
import { Check, Leaf, MessageSquareText, ShieldCheck, Smartphone, Zap } from "lucide-react";

export const metadata: Metadata = {
  title: "Welcome | Limely",
};

const points = [
  { Icon: MessageSquareText, text: "An assistant that restocks your weekly groceries" },
  { Icon: ShieldCheck, text: "It only spends within limits you set" },
  { Icon: Check, text: "Every payment checked before money moves" },
];

export default function WelcomePage() {
  return (
    <main className="mx-auto flex min-h-dvh w-full max-w-md flex-col bg-lime">
      <section aria-hidden="true" className="relative h-[42dvh] min-h-72 overflow-hidden px-6 pt-6">
        <p className="flex items-center gap-2 font-heading text-2xl font-bold text-ink">
          <span className="flex size-9 items-center justify-center rounded-xl bg-ink text-lime">
            <Leaf size={18} />
          </span>
          Limely
        </p>
        <span className="absolute left-[10%] top-[30%] size-36 rounded-full bg-[#e24a33] shadow-[inset_-10px_-10px_0_rgba(0,0,0,0.12)]" />
        <span className="absolute left-[40%] top-[22%] size-32 rounded-full bg-[#f0b414] shadow-[inset_-10px_-10px_0_rgba(0,0,0,0.12)]" />
        <span className="absolute right-[6%] top-[45%] size-32 rounded-full bg-[#4f9a2e] shadow-[inset_-10px_-10px_0_rgba(0,0,0,0.12)]" />
        <span className="absolute left-[33%] top-[56%] size-20 rounded-full bg-white shadow-[inset_-8px_-8px_0_rgba(0,0,0,0.08)]" />
        <span className="absolute bottom-10 left-6 inline-flex items-center gap-1.5 rounded-full bg-ink px-3.5 py-1.5 text-xs font-bold text-lime">
          <Zap size={13} /> Delivery in 12 minutes
        </span>
      </section>

      <section className="-mt-6 flex flex-1 flex-col rounded-t-[28px] bg-white px-6 pb-[max(20px,env(safe-area-inset-bottom))] pt-7">
        <h1 className="font-heading text-[28px] font-bold leading-tight tracking-tight text-ink">
          Groceries in minutes. Restocked for you, safely.
        </h1>
        <ul className="mt-5 space-y-3">
          {points.map(({ Icon, text }) => (
            <li key={text} className="flex items-start gap-3 text-sm leading-6 text-ink">
              <span className="flex size-8 shrink-0 items-center justify-center rounded-lg bg-lime-tint text-ink">
                <Icon size={16} aria-hidden="true" />
              </span>
              {text}
            </li>
          ))}
        </ul>

        <div className="mt-auto pt-8">
          <Link
            href="/login"
            className="flex min-h-14 w-full items-center justify-center gap-2 rounded-2xl bg-ink px-6 text-base font-bold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
          >
            <Smartphone size={18} className="text-lime" aria-hidden="true" /> Continue with phone number
          </Link>
          <Link
            href="/"
            className="mt-2 flex min-h-12 items-center justify-center text-sm font-semibold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
          >
            Browse as guest
          </Link>
          <p className="mt-3 text-center text-xs text-muted">
            By continuing you agree to our Terms and Privacy Policy.
          </p>
        </div>
      </section>
    </main>
  );
}
