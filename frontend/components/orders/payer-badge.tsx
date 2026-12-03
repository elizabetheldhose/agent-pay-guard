import { Bot, Sparkles, User } from "lucide-react";
import { ASSISTANT_LABEL } from "@/lib/orders";

/** Who paid: "You", Limely Assistant (sparkles), or an agent by its own name (robot). The text always says it. */
export function PayerBadge({ payer, label }: { payer: "USER" | "AGENT"; label: string }) {
  const Icon = payer === "USER" ? User : label === ASSISTANT_LABEL ? Sparkles : Bot;
  return (
    <span
      className={`inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-xs font-bold ${
        payer === "USER" ? "bg-lime text-ink" : "bg-ink text-white"
      }`}
    >
      <Icon size={12} aria-hidden="true" />
      <span className="sr-only">Paid by </span>
      {label}
    </span>
  );
}
