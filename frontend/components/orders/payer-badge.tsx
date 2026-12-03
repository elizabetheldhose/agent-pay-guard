import { Bot, User } from "lucide-react";

/** Who paid: "You" or an agent (Limely Assistant, or the agent's own name). */
export function PayerBadge({ payer, label }: { payer: "USER" | "AGENT"; label: string }) {
  const Icon = payer === "USER" ? User : Bot;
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
