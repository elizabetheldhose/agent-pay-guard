import Link from "next/link";
import { House, Layers3, ReceiptText, ShieldCheck } from "lucide-react";

const items = [
  { label: "Home", href: "/", Icon: House },
  { label: "Categories", href: "/#categories", Icon: Layers3 },
  { label: "Orders", href: "/orders", Icon: ReceiptText },
  { label: "Limits", href: "/limits", Icon: ShieldCheck },
];

export function StoreNavigation() {
  return (
    <nav
      aria-label="Main navigation"
      className="fixed inset-x-0 bottom-3 z-20 mx-auto flex w-[min(100%-24px,420px)] justify-around rounded-full border border-line bg-white/95 px-2 py-1.5 shadow-[0_8px_32px_rgba(18,20,16,0.13)] backdrop-blur"
    >
      {items.map(({ label, href, Icon }) => (
        <Link
          key={label}
          href={href}
          className="flex min-h-11 min-w-16 flex-col items-center justify-center gap-0.5 rounded-full px-2 text-[10px] font-semibold text-muted transition-colors hover:bg-ground hover:text-ink focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ink"
        >
          <Icon size={17} aria-hidden="true" />
          <span>{label}</span>
        </Link>
      ))}
    </nav>
  );
}
