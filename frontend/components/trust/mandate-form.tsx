"use client";

import { useEffect, useMemo, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { Check, Plus, ShieldCheck, X } from "lucide-react";
import { ErrorMessage, inputClass, primaryButtonClass } from "@/components/auth/auth-ui";
import { formatPaise, type CategoryDto } from "@/lib/api";
import {
  createMandate,
  listAgents,
  listSellers,
  previewMandate,
  rupeesToPaise,
  TrustRequestError,
  type Agent,
  type ConsentPreview,
  type MandateTerms,
  type Seller,
} from "@/lib/trust";

// Matches docs/designs/Mandate approval@2x.png: one summary card with an Edit button per rule,
// category chips, then "Approve these limits" / "Not now". Below the card the exact consent text
// written by the server is shown, and approving sends that text's hash: what the user reads is
// exactly what is stored.

type Row = "weekly" | "perOrder" | "ask" | "validity";

const chipBase =
  "inline-flex min-h-11 items-center gap-1.5 rounded-full px-4 text-[15px] font-semibold focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink";
const chipOn = `${chipBase} bg-ink text-white`;
const chipOff = `${chipBase} border border-line bg-white text-ink`;
const editButton =
  "inline-flex min-h-11 shrink-0 items-center rounded-full border border-line bg-white px-5 text-[15px] font-semibold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink";

const shortDate = new Intl.DateTimeFormat("en-IN", { day: "numeric", month: "short", timeZone: "Asia/Kolkata" });

function errorText(error: unknown) {
  return error instanceof TrustRequestError ? error.message : "Something went wrong. Please try again.";
}

/** Rupee amounts in this screen are whole rupees: "₹3,000", not "₹3,000.00". */
function rupees(paise: number) {
  return formatPaise(paise).replace(/\.00$/, "");
}

async function fetchCategories(): Promise<CategoryDto[]> {
  const response = await fetch("/api/categories", { cache: "no-store", headers: { Accept: "application/json" } });
  if (!response.ok) throw new TrustRequestError(response.status, "We couldn’t load categories.");
  return response.json() as Promise<CategoryDto[]>;
}

export function MandateForm() {
  const router = useRouter();
  const [agents, setAgents] = useState<Agent[] | null>(null);
  const [categories, setCategories] = useState<CategoryDto[]>([]);
  const [sellers, setSellers] = useState<Seller[]>([]);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [openedAt] = useState(() => Date.now());

  const [agentId, setAgentId] = useState("");
  const [weekly, setWeekly] = useState("3000");
  const [perOrder, setPerOrder] = useState("1500");
  const [askAbove, setAskAbove] = useState("1000");
  const [askNewSellers, setAskNewSellers] = useState(true);
  const [trustedSellers, setTrustedSellers] = useState<number[]>([]);
  const [validityDays, setValidityDays] = useState<7 | 30>(7);
  // Least privilege: no category is allowed until the user adds it.
  const [chosen, setChosen] = useState<string[]>([]);

  const [editing, setEditing] = useState<Row | null>(null);
  const [adding, setAdding] = useState(false);
  const [preview, setPreview] = useState<{ key: string; value: ConsentPreview } | null>(null);
  const [previewError, setPreviewError] = useState<string | null>(null);
  const [approving, setApproving] = useState(false);
  const [approveError, setApproveError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    Promise.all([listAgents(), fetchCategories(), listSellers()])
      .then(([loadedAgents, loadedCategories, loadedSellers]) => {
        if (cancelled) return;
        const active = loadedAgents.filter((a) => a.status === "ACTIVE");
        setAgents(active);
        // /limits/new?agent=<id> (from "Turn on Limely Assistant") pre-selects that agent.
        const wanted = new URLSearchParams(window.location.search).get("agent");
        setAgentId(active.find((a) => a.agentId === wanted)?.agentId ?? active[0]?.agentId ?? "");
        setCategories(loadedCategories);
        setSellers(loadedSellers);
        // Sellers Limely has verified are trusted by default; anyone else needs the user's OK.
        setTrustedSellers(loadedSellers.filter((s) => s.verified).map((s) => s.id));
      })
      .catch((error: unknown) => {
        if (!cancelled) setLoadError(errorText(error));
      });
    return () => {
      cancelled = true;
    };
  }, []);

  // Client-side checks only make the screen helpful; the server validates everything again.
  const { terms, errors } = useMemo(() => {
    const found: Partial<Record<Row | "categories", string>> = {};
    const weeklyPaise = rupeesToPaise(weekly);
    const perOrderPaise = rupeesToPaise(perOrder);
    const askPaise = askAbove.trim() === "0" ? 0 : rupeesToPaise(askAbove);
    if (weeklyPaise === null) found.weekly = "Enter a whole number of rupees.";
    else if (weeklyPaise > 10_000_000) found.weekly = "The weekly budget can be at most ₹1,00,000.";
    if (perOrderPaise === null) found.perOrder = "Enter a whole number of rupees.";
    else if (weeklyPaise !== null && perOrderPaise > weeklyPaise) found.perOrder = "Must not be more than the weekly budget.";
    if (askPaise === null) found.ask = "Enter a whole number of rupees (0 to always ask).";
    else if (perOrderPaise !== null && askPaise > perOrderPaise) found.ask = "Must not be more than the per-order limit.";
    if (chosen.length === 0) found.categories = "Add at least one category your assistant may shop in.";
    const valid = agentId && weeklyPaise !== null && perOrderPaise !== null && askPaise !== null
      && Object.keys(found).length === 0;
    const built: MandateTerms | null = valid
      ? {
          agentId,
          weeklyLimitPaise: weeklyPaise,
          perOrderLimitPaise: perOrderPaise,
          askAbovePaise: askPaise,
          // Keep catalog order so the same choice always produces the same request.
          allowedCategories: categories.map((c) => c.slug).filter((slug) => chosen.includes(slug)),
          allowedSellerIds: askNewSellers ? [...trustedSellers].sort((a, b) => a - b) : [],
          newSellerRequiresApproval: askNewSellers,
          validityDays,
        }
      : null;
    return { terms: built, errors: found };
  }, [agentId, weekly, perOrder, askAbove, chosen, categories, askNewSellers, trustedSellers, validityDays]);

  const termsKey = terms ? JSON.stringify(terms) : null;

  // Fetch the server's consent text for the current terms (debounced while typing).
  useEffect(() => {
    if (!terms || !termsKey) return;
    let cancelled = false;
    const timer = setTimeout(() => {
      previewMandate(terms)
        .then((value) => {
          if (!cancelled) {
            setPreview({ key: termsKey, value });
            setPreviewError(null);
          }
        })
        .catch((error: unknown) => {
          if (!cancelled) setPreviewError(errorText(error));
        });
    }, 300);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [terms, termsKey]);

  const currentPreview = preview && preview.key === termsKey ? preview.value : null;

  async function approve() {
    if (!terms || !currentPreview) return;
    setApproving(true);
    setApproveError(null);
    try {
      await createMandate(terms, currentPreview.consentHash);
      router.push("/limits");
    } catch (error) {
      setApproveError(errorText(error));
      setApproving(false);
    }
  }

  if (loadError) return <ErrorMessage>{loadError}</ErrorMessage>;
  if (!agents) return <div className="mt-20 h-96 animate-pulse rounded-[28px] bg-ground" aria-busy="true" />;

  if (agents.length === 0) {
    return (
      <div className="mt-6">
        <CloseLink />
        <h1 className="mt-6 font-heading text-[32px] font-bold leading-tight tracking-tight text-ink">
          Connect an assistant first
        </h1>
        <p className="mt-2 text-base text-muted">Paste your assistant’s public key on the Limits page, then come back.</p>
        <Link href="/limits" className={`${primaryButtonClass} mt-8`}>Go to Limits</Link>
      </div>
    );
  }

  const weeklyPaise = rupeesToPaise(weekly);
  const perOrderPaise = rupeesToPaise(perOrder);
  const askPaise = askAbove.trim() === "0" ? 0 : rupeesToPaise(askAbove);
  const askParts = [
    askNewSellers ? "new sellers" : null,
    askPaise !== null && perOrderPaise !== null && askPaise < perOrderPaise ? `orders over ${rupees(askPaise)}` : null,
  ].filter(Boolean) as string[];
  const askSummary = askParts.length === 0 ? "Nothing within these limits" : askParts.join(", ");
  const until = shortDate.format(new Date(openedAt + validityDays * 86_400_000));
  const toggleRow = (row: Row) => setEditing(editing === row ? null : row);
  const unchosen = categories.filter((c) => !chosen.includes(c.slug));
  const agentName = agents.find((a) => a.agentId === agentId)?.name;

  return (
    <div className="flex flex-1 flex-col">
      <div className="flex justify-end">
        <CloseLink />
      </div>

      <div className="mt-2 flex size-16 items-center justify-center rounded-[22px] bg-lime" aria-hidden="true">
        <ShieldCheck size={26} strokeWidth={2.2} className="text-ink" />
      </div>
      <h1 className="mt-6 font-heading text-[32px] font-bold leading-[1.15] tracking-tight text-ink">
        Let your assistant shop within your limits
      </h1>
      <p className="mt-3 text-base leading-7 text-muted">
        Your assistant can pay for groceries only inside these rules. Anything outside them comes to you first.
      </p>

      {agents.length > 1 ? (
        <div className="mt-5 flex flex-wrap gap-2" role="group" aria-label="Assistant">
          {agents.map((agent) => (
            <button
              key={agent.agentId}
              type="button"
              aria-pressed={agentId === agent.agentId}
              onClick={() => setAgentId(agent.agentId)}
              className={agentId === agent.agentId ? chipOn : chipOff}
            >
              {agent.name}
            </button>
          ))}
        </div>
      ) : (
        <p className="mt-3 text-sm text-muted">
          For <span className="font-semibold text-ink">{agentName}</span>
        </p>
      )}

      <section aria-label="Your limits" className="mt-6 overflow-hidden rounded-[28px] border border-line bg-white">
        <RuleRow icon="₹" label="Weekly budget" value={weeklyPaise ? `Up to ${rupees(weeklyPaise)}` : "Not set"}
          open={editing === "weekly"} onToggle={() => toggleRow("weekly")} error={errors.weekly}>
          <AmountInput id="weekly" label="Weekly budget in rupees" hint="Monday to Sunday, India time"
            value={weekly} onChange={setWeekly} invalid={!!errors.weekly} />
        </RuleRow>
        <RuleRow icon="1×" label="Per order" value={perOrderPaise ? `Up to ${rupees(perOrderPaise)}` : "Not set"}
          open={editing === "perOrder"} onToggle={() => toggleRow("perOrder")} error={errors.perOrder}>
          <AmountInput id="perOrder" label="Per-order limit in rupees" value={perOrder} onChange={setPerOrder}
            invalid={!!errors.perOrder} />
        </RuleRow>
        <RuleRow icon="?" label="Ask me first for" value={askSummary.charAt(0).toUpperCase() + askSummary.slice(1)}
          open={editing === "ask"} onToggle={() => toggleRow("ask")} error={errors.ask}>
          <AmountInput id="askAbove" label="Ask me for orders over (rupees)" hint="0 asks for every order"
            value={askAbove} onChange={setAskAbove} invalid={!!errors.ask} />
          <label className="mt-4 flex min-h-11 items-center gap-3 text-[15px] text-ink">
            <input type="checkbox" checked={askNewSellers} onChange={(e) => setAskNewSellers(e.target.checked)}
              className="size-5 accent-ink" />
            New sellers (anyone not chosen below)
          </label>
          {askNewSellers && (
            <div className="mt-2 flex flex-wrap gap-2" role="group" aria-label="Sellers your assistant may use without asking">
              {sellers.map((seller) => {
                const on = trustedSellers.includes(seller.id);
                return (
                  <button key={seller.id} type="button" aria-pressed={on}
                    onClick={() => setTrustedSellers(on ? trustedSellers.filter((id) => id !== seller.id)
                      : [...trustedSellers, seller.id])}
                    className={on ? chipOn : chipOff}>
                    {on && <Check size={15} aria-hidden="true" />} {seller.name}
                  </button>
                );
              })}
            </div>
          )}
        </RuleRow>
        <RuleRow icon={`${validityDays}d`} label="Valid for" value={`${validityDays} days, until ${until}`}
          open={editing === "validity"} onToggle={() => toggleRow("validity")}>
          <div className="flex gap-2" role="group" aria-label="Valid for">
            {([7, 30] as const).map((days) => (
              <button key={days} type="button" aria-pressed={validityDays === days}
                onClick={() => setValidityDays(days)} className={validityDays === days ? chipOn : chipOff}>
                {days} days
              </button>
            ))}
          </div>
        </RuleRow>

        <div className="border-t border-line px-6 py-5">
          <p id="categories-label" className="text-[15px] text-muted">Allowed categories</p>
          <div className="mt-3 flex flex-wrap gap-2" role="group" aria-labelledby="categories-label">
            {categories.filter((c) => chosen.includes(c.slug)).map((category) => (
              <button key={category.slug} type="button"
                onClick={() => setChosen(chosen.filter((slug) => slug !== category.slug))}
                aria-label={`Remove ${category.name}`} className={chipOn}>
                {category.name} <X size={14} aria-hidden="true" className="opacity-70" />
              </button>
            ))}
            {unchosen.length > 0 && (
              <button type="button" aria-expanded={adding} onClick={() => setAdding(!adding)}
                className={`${chipBase} border border-dashed border-muted/60 bg-white font-normal text-ink`}>
                <Plus size={15} aria-hidden="true" /> Add
              </button>
            )}
          </div>
          {adding && unchosen.length > 0 && (
            <div className="mt-3 flex flex-wrap gap-2 rounded-2xl bg-ground p-3" role="group" aria-label="Add a category">
              {unchosen.map((category) => (
                <button key={category.slug} type="button"
                  onClick={() => setChosen([...chosen, category.slug])} className={chipOff}>
                  <Plus size={14} aria-hidden="true" /> {category.name}
                </button>
              ))}
            </div>
          )}
          {errors.categories && <p className="mt-3 text-sm text-muted">{errors.categories}</p>}
        </div>
      </section>

      <section aria-labelledby="consent-heading" className="mt-6">
        <h2 id="consent-heading" className="text-[15px] font-semibold text-ink">Exactly what you’re approving</h2>
        {currentPreview ? (
          <>
            <pre className="mt-2 whitespace-pre-wrap rounded-2xl bg-ground p-4 font-sans text-[15px] leading-7 text-ink">
              {currentPreview.consentText}
            </pre>
            <p className="mt-2 break-all text-xs text-muted">Fingerprint (SHA-256) {currentPreview.consentHash}</p>
          </>
        ) : (
          <p className="mt-2 rounded-2xl bg-ground p-4 text-sm text-muted" aria-live="polite">
            {previewError ?? (terms ? "Preparing the summary…" : "Finish the rules above to see the summary you approve.")}
          </p>
        )}
      </section>

      <div className="sticky bottom-0 -mx-6 mt-8 border-t border-line bg-white px-6 pb-[max(16px,env(safe-area-inset-bottom))] pt-4">
        {approveError && <ErrorMessage>{approveError}</ErrorMessage>}
        <button type="button" onClick={() => void approve()} disabled={!currentPreview || approving}
          className={`${primaryButtonClass} mt-2`}>
          {approving ? "Approving…" : "Approve these limits"}
        </button>
        <Link href="/limits"
          className="mt-2 flex min-h-12 items-center justify-center text-base font-semibold text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink">
          Not now
        </Link>
      </div>
    </div>
  );
}

function CloseLink() {
  return (
    <Link href="/limits" aria-label="Close"
      className="flex size-11 items-center justify-center rounded-full bg-ground text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink">
      <X size={20} aria-hidden="true" />
    </Link>
  );
}

function RuleRow(props: {
  icon: string;
  label: string;
  value: string;
  open: boolean;
  onToggle: () => void;
  error?: string;
  children: React.ReactNode;
}) {
  return (
    <div className="border-t border-line px-6 py-5 first:border-t-0">
      <div className="flex items-center gap-4">
        <div className="flex size-10 shrink-0 items-center justify-center rounded-2xl bg-lime-tint text-sm font-bold text-ink"
          aria-hidden="true">
          {props.icon}
        </div>
        <div className="min-w-0 flex-1">
          <p className="text-[15px] text-muted">{props.label}</p>
          <p className="font-heading text-lg font-bold leading-snug text-ink">{props.value}</p>
        </div>
        <button type="button" onClick={props.onToggle} aria-expanded={props.open}
          aria-label={`${props.open ? "Done editing" : "Edit"} ${props.label.toLowerCase()}`} className={editButton}>
          {props.open ? "Done" : "Edit"}
        </button>
      </div>
      {props.open && <div className="mt-4">{props.children}</div>}
      {props.error && <ErrorMessage>{props.error}</ErrorMessage>}
    </div>
  );
}

function AmountInput(props: {
  id: string;
  label: string;
  hint?: string;
  value: string;
  onChange: (value: string) => void;
  invalid: boolean;
}) {
  return (
    <div>
      <label htmlFor={props.id} className="text-sm font-semibold text-ink">
        {props.label}
        {props.hint && <span className="font-normal text-muted"> ({props.hint})</span>}
      </label>
      <div className="relative mt-2">
        <span className="pointer-events-none absolute left-4 top-1/2 -translate-y-1/2 text-base text-muted" aria-hidden="true">₹</span>
        <input id={props.id} inputMode="numeric" autoComplete="off" autoFocus value={props.value}
          onChange={(e) => props.onChange(e.target.value)} aria-invalid={props.invalid || undefined}
          className={`${inputClass} pl-9 tabular-nums`} />
      </div>
    </div>
  );
}
