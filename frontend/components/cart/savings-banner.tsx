import { BadgePercent } from "lucide-react";
import { formatPaise } from "@/lib/api";

/** The green "You save" banner shared by the cart and checkout. Renders nothing when there is no saving. */
export function SavingsBanner({ savingsPaise }: { savingsPaise: number }) {
  if (savingsPaise <= 0) return null;
  return (
    <p className="mt-4 flex items-center gap-2 rounded-2xl bg-success px-4 py-3 text-sm font-semibold text-white">
      <BadgePercent size={18} aria-hidden="true" />
      You save {formatPaise(savingsPaise)} on this order
    </p>
  );
}
