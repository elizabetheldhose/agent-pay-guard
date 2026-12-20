import { Check, Clock, ShieldAlert, X } from "lucide-react";
import { useDemo } from "@/components/demo/demo-provider";
import { formatPaise } from "@/lib/api";
import { EARLIER_ORDER_LABEL } from "@/lib/demo";
import type { ExecutionState, Payment } from "@/lib/trust";

const timeFormat = new Intl.DateTimeFormat("en-IN", {
  day: "numeric",
  month: "short",
  hour: "numeric",
  minute: "2-digit",
  timeZone: "Asia/Kolkata",
});

interface Presentation {
  label: string;
  hint?: string;
  tone: string;
  icon: typeof Check;
  busy?: boolean;
}

const PRESENTATION: Record<ExecutionState, Presentation> = {
  PENDING: { label: "Paying…", tone: "bg-ground text-ink", icon: Clock, busy: true },
  EXECUTING: { label: "Paying…", tone: "bg-ground text-ink", icon: Clock, busy: true },
  SUCCEEDED: { label: "Paid", tone: "bg-lime text-ink", icon: Check },
  FAILED: {
    label: "Failed (budget returned)",
    hint: "The bank declined it. Nothing was charged and the amount is back in your weekly limit.",
    tone: "bg-red-50 text-red-800",
    icon: X,
  },
  UNKNOWN: {
    label: "Checking with the bank…",
    hint: "No answer yet. We’re asking again, and the amount stays set aside until we know.",
    tone: "bg-ground text-ink",
    icon: Clock,
    busy: true,
  },
  MANUAL_REVIEW: {
    label: "Needs review",
    hint: "We couldn’t confirm this payment. The amount stays set aside until it is checked by hand.",
    tone: "bg-amber-100 text-amber-900",
    icon: ShieldAlert,
  },
  CANCELLED: {
    label: "Cancelled (budget returned)",
    hint: "You revoked the limits before this payment started. Nothing was charged.",
    tone: "bg-ground text-ink",
    icon: X,
  },
};

export function RecentPayments({ payments }: { payments: Payment[] }) {
  const demo = useDemo()?.demo === true;
  // In the demo the seeded order is the account's oldest payment: the last row of a list that is not cut off.
  const earliest = demo && payments.length < 20 ? payments[payments.length - 1]?.attemptId : null;
  return (
    <section aria-labelledby="payments-heading" className="rounded-[28px] border border-line bg-white p-6">
      <h2
        id="payments-heading"
        className="flex items-center gap-2 text-xs font-bold uppercase tracking-[0.13em] text-success"
      >
        Recent payments
      </h2>
      <ul className="mt-4 space-y-3" aria-live="polite">
        {payments.map((payment) => {
          const view = PRESENTATION[payment.executionState];
          const Icon = view.icon;
          return (
            <li key={payment.attemptId} className="rounded-2xl border border-line p-4">
              <div className="flex items-baseline justify-between gap-3">
                <p className="font-semibold text-ink">{payment.agentName}</p>
                <p className="font-heading text-lg font-bold tabular-nums text-ink">{formatPaise(payment.amountPaise)}</p>
              </div>
              <p className={`mt-2 inline-flex items-center gap-1.5 rounded-full px-3 py-1 text-xs font-bold ${view.tone}`}>
                <Icon size={13} aria-hidden="true" className={view.busy ? "motion-safe:animate-pulse" : undefined} />
                {view.label}
              </p>
              {view.hint && <p className="mt-2 text-sm leading-6 text-muted">{view.hint}</p>}
              <p className="mt-1 text-xs text-muted">
                {timeFormat.format(new Date(payment.createdAt))}
                {payment.attemptId === earliest && <span className="ml-2 font-semibold text-ink">{EARLIER_ORDER_LABEL}</span>}
              </p>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
