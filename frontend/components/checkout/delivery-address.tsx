import { Clock3, House } from "lucide-react";
import { DEMO_ADDRESS } from "@/lib/checkout";

/** The fixed demo delivery address, shown on the cart and on checkout. */
export function DeliveryAddress() {
  return (
    <section
      aria-label="Delivery address"
      className="mt-5 flex items-center gap-3 rounded-2xl border border-line bg-white p-4"
    >
      <span className="flex size-10 shrink-0 items-center justify-center rounded-full bg-lime-tint text-success">
        <House size={19} aria-hidden="true" />
      </span>
      <div className="min-w-0 flex-1">
        <p className="text-sm font-bold text-ink">Delivering to {DEMO_ADDRESS.label}</p>
        <p className="truncate text-xs text-muted">{DEMO_ADDRESS.line}</p>
      </div>
      <span className="inline-flex shrink-0 items-center gap-1 rounded-full bg-lime-tint px-2.5 py-1 text-xs font-bold text-ink">
        <Clock3 size={13} aria-hidden="true" /> {DEMO_ADDRESS.eta}
      </span>
    </section>
  );
}
