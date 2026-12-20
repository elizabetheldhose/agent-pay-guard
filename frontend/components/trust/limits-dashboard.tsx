"use client";

import { useCallback, useEffect, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { BadgeCheck, Bot, Check, Plus, ShieldAlert, ShieldCheck, Sparkles, X } from "lucide-react";
import { useAuth } from "@/components/auth/auth-provider";
import { formatPaise } from "@/lib/api";
import { enableAssistant, AssistantRequestError } from "@/lib/assistant";
import { RecentPayments } from "@/components/trust/recent-payments";
import {
  ACTIVE_PAYMENT_STATES,
  approveAttempt,
  declineAttempt,
  ledgerLabel,
  listAgents,
  listLedger,
  listMandates,
  listPayments,
  listPending,
  registerAgent,
  revokeAgent,
  revokeMandate,
  TrustRequestError,
  verifyLedger,
  type Agent,
  type LedgerEntry,
  type LedgerVerification,
  type Mandate,
  type Payment,
  type PendingAttempt,
} from "@/lib/trust";
import { pluralize } from "@/lib/plural";

const card = "rounded-[28px] border border-line bg-white p-6";
const eyebrow = "flex items-center gap-2 text-xs font-bold uppercase tracking-[0.13em] text-success";
const pillButton =
  "inline-flex min-h-11 items-center justify-center gap-2 rounded-full px-5 text-sm font-semibold focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:opacity-60";

interface Data {
  mandates: Mandate[];
  agents: Agent[];
  pending: PendingAttempt[];
  payments: Payment[];
  ledger: LedgerEntry[];
  verification: LedgerVerification;
}

async function fetchData(): Promise<Data> {
  const [mandates, agents, pending, payments, ledger, verification] = await Promise.all([
    listMandates(),
    listAgents(),
    listPending(),
    listPayments(),
    listLedger(10),
    verifyLedger(),
  ]);
  return { mandates, agents, pending, payments, ledger, verification };
}

/** Changes whenever a payment appears or moves to another state. */
const paymentsKey = (payments: Payment[]) => payments.map((p) => `${p.attemptId}:${p.executionState}`).join("|");

function message(error: unknown) {
  return error instanceof TrustRequestError ? error.message : "Something went wrong. Please try again.";
}

const dateFormat = new Intl.DateTimeFormat("en-IN", { day: "numeric", month: "short", timeZone: "Asia/Kolkata" });
const timeFormat = new Intl.DateTimeFormat("en-IN", {
  day: "numeric",
  month: "short",
  hour: "numeric",
  minute: "2-digit",
  timeZone: "Asia/Kolkata",
});

export function LimitsDashboard() {
  const { status } = useAuth();
  const [data, setData] = useState<Data | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      setData(await fetchData());
      setLoadError(null);
    } catch (error) {
      setLoadError(message(error));
    }
  }, []);

  useEffect(() => {
    if (status !== "signedIn") return;
    let cancelled = false;
    fetchData()
      .then((fresh) => {
        if (!cancelled) setData(fresh);
      })
      .catch((error: unknown) => {
        if (!cancelled) setLoadError(message(error));
      });
    return () => {
      cancelled = true;
    };
  }, [status]);

  // Live payment statuses. While a payment is still being worked on, look every 2 s; otherwise every
  // 8 s, in case an agent started a new one. Only the cheap payments list is fetched; when any payment
  // changed state, everything is reloaded so the weekly bar and the ledger move with it
  // (a failed payment gives its budget back).
  const currentKey = data ? paymentsKey(data.payments) : null;
  const anyActive = data ? data.payments.some((p) => ACTIVE_PAYMENT_STATES.has(p.executionState)) : false;
  useEffect(() => {
    if (status !== "signedIn" || currentKey === null) return;
    const timer = window.setInterval(
      () => {
        if (document.hidden) return;
        listPayments()
          .then((fresh) => (paymentsKey(fresh) !== currentKey ? load() : undefined))
          .catch(() => undefined);
      },
      anyActive ? 2000 : 8000,
    );
    return () => window.clearInterval(timer);
  }, [status, currentKey, anyActive, load]);

  if (status !== "signedIn") {
    return (
      <section className={card}>
        <p className={eyebrow}>Limits</p>
        <h2 className="mt-3 font-heading text-2xl font-bold tracking-tight text-ink">Your limits, your say.</h2>
        <p className="mt-2 text-sm leading-6 text-muted">
          Sign in to let a shopping agent pay for you, only within limits you approve.
        </p>
      </section>
    );
  }

  if (loadError && !data) {
    return (
      <section className={card}>
        <p role="alert" className="text-sm text-muted">{loadError}</p>
        <button type="button" onClick={() => void load()} className={`${pillButton} mt-4 border border-line text-ink`}>
          Try again
        </button>
      </section>
    );
  }

  if (!data) {
    return <div className="h-64 animate-pulse rounded-[28px] bg-white" aria-busy="true" aria-label="Loading limits" />;
  }

  const live = data.mandates.filter((m) => m.status === "ACTIVE");
  const past = data.mandates.filter((m) => m.status !== "ACTIVE");

  return (
    <>
      {data.pending.length > 0 && <NeedsYourOk pending={data.pending} onChange={load} />}

      <section aria-labelledby="limits-heading" className={card}>
        <div className="flex items-start justify-between gap-3">
          <div>
            <h2 id="limits-heading" className={eyebrow}>
              <ShieldCheck size={15} aria-hidden="true" /> Limits
            </h2>
            <p className="mt-3 font-heading text-2xl font-bold tracking-tight text-ink">Your limits, your say.</p>
          </div>
        </div>
        {live.length === 0 && (
          <p className="mt-2 text-sm leading-6 text-muted">
            No agent can pay for you right now. Turn on Limely Assistant or connect a custom agent below, then approve its limits.
          </p>
        )}
        <ul className="mt-4 space-y-3">
          {live.map((mandate) => (
            <MandateCard key={mandate.id} mandate={mandate} onChange={load} />
          ))}
        </ul>
        <Link
          href="/limits/new"
          aria-disabled={data.agents.every((a) => a.status !== "ACTIVE")}
          className={`${pillButton} mt-5 w-full bg-lime text-ink aria-disabled:pointer-events-none aria-disabled:opacity-50`}
        >
          <Plus size={16} aria-hidden="true" /> Set new limits
        </Link>
        {past.length > 0 && (
          <details className="mt-5 text-sm">
            <summary className="cursor-pointer font-semibold text-ink">Past limits ({past.length})</summary>
            <ul className="mt-3 space-y-2 text-muted">
              {past.map((m) => (
                <li key={m.id} className="flex justify-between gap-3">
                  <span>{m.agentName} · {formatPaise(m.weeklyLimitPaise)}/week</span>
                  <span className="font-semibold">{m.status === "REVOKED" ? "Revoked" : "Expired"}</span>
                </li>
              ))}
            </ul>
          </details>
        )}
      </section>

      {data.payments.length > 0 && <RecentPayments payments={data.payments} />}

      <AssistantCard agents={data.agents} mandates={data.mandates} />

      <AgentsSection agents={data.agents} onChange={load} />
      <LedgerSection entries={data.ledger} verification={data.verification} />
    </>
  );
}

function MandateCard({ mandate, onChange }: { mandate: Mandate; onChange: () => Promise<void> }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const { spentPaise, remainingPaise } = mandate.thisWeek;
  const percent = Math.min(100, Math.round((spentPaise / mandate.weeklyLimitPaise) * 100));

  async function revoke() {
    setBusy(true);
    setError(null);
    try {
      await revokeMandate(mandate.id);
      await onChange();
    } catch (e) {
      setError(message(e));
      setBusy(false);
    }
  }

  return (
    <li className="rounded-2xl border border-line p-4">
      <div className="flex items-baseline justify-between gap-3">
        <p className="font-semibold text-ink">{mandate.agentName}</p>
        <p className="text-xs text-muted">until {dateFormat.format(new Date(mandate.validUntil))}</p>
      </div>
      <div className="mt-3 flex items-baseline justify-between text-sm">
        <span className="text-muted">This week</span>
        <span className="tabular-nums">
          <span className="font-semibold text-ink">{formatPaise(spentPaise)}</span>
          <span className="text-muted"> of {formatPaise(mandate.weeklyLimitPaise)}</span>
        </span>
      </div>
      <div
        role="progressbar"
        aria-label={`Spent this week by ${mandate.agentName}`}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={percent}
        className="mt-2 h-2.5 overflow-hidden rounded-full bg-ground"
      >
        <div className="h-full rounded-full bg-lime" style={{ width: `${percent}%` }} />
      </div>
      <p className="mt-2 text-sm text-muted">
        <span className="font-semibold text-success">{formatPaise(remainingPaise)}</span> left · up to{" "}
        {formatPaise(mandate.perOrderLimitPaise)} per order
        {mandate.askAbovePaise < mandate.perOrderLimitPaise && <> · asks above {formatPaise(mandate.askAbovePaise)}</>}
      </p>
      <p className="mt-1 break-all text-xs text-muted">Mandate {mandate.id}</p>
      {!confirming ? (
        <button
          type="button"
          onClick={() => setConfirming(true)}
          className={`${pillButton} mt-3 border border-line text-ink`}
        >
          Revoke
        </button>
      ) : (
        <div className="mt-3 rounded-2xl bg-ground p-3" role="group" aria-label="Confirm revoke">
          <p className="text-sm text-ink">
            Revoke these limits? {mandate.agentName} won’t be able to pay for anything until you approve new ones.
          </p>
          <div className="mt-3 flex gap-2">
            <button type="button" disabled={busy} onClick={() => void revoke()} className={`${pillButton} bg-ink text-white`}>
              {busy ? "Revoking…" : "Yes, revoke"}
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() => setConfirming(false)}
              className={`${pillButton} border border-line bg-white text-ink`}
            >
              Keep
            </button>
          </div>
        </div>
      )}
      {error && <p role="alert" className="mt-2 text-sm font-medium text-red-800">{error}</p>}
    </li>
  );
}

function NeedsYourOk({ pending, onChange }: { pending: PendingAttempt[]; onChange: () => Promise<void> }) {
  const [busyId, setBusyId] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  async function act(attempt: PendingAttempt, approve: boolean) {
    setBusyId(attempt.attemptId);
    setNotice(null);
    try {
      const decision = approve ? await approveAttempt(attempt.attemptId) : await declineAttempt(attempt.attemptId);
      if (approve && decision.state !== "APPROVED") {
        setNotice(`Not approved: ${decision.reason ?? "a limit no longer allows it."}`);
      } else {
        setNotice(approve ? "Approved." : "Declined.");
      }
      await onChange();
    } catch (e) {
      setNotice(message(e));
    } finally {
      setBusyId(null);
    }
  }

  const waiting = pending.some((attempt) => !attempt.expired);
  return (
    <section
      aria-labelledby="needs-ok-heading"
      className={`rounded-[28px] bg-white p-6 ${waiting ? "border-2 border-lime" : "border border-line"}`}
    >
      <h2 id="needs-ok-heading" className={eyebrow}>
        <ShieldAlert size={15} aria-hidden="true" /> Needs your OK
      </h2>
      <ul className="mt-4 space-y-3">
        {pending.map((attempt) => (
          <li
            key={attempt.attemptId}
            className={`rounded-2xl border border-line p-4 ${attempt.expired ? "bg-ground opacity-80" : ""}`}
          >
            <div className="flex items-baseline justify-between gap-3">
              <p className="font-semibold text-ink">
                {attempt.agentName}
                {attempt.expired && (
                  <span className="ml-2 rounded-full bg-white px-2 py-0.5 text-xs font-bold text-muted">Expired</span>
                )}
              </p>
              <p className="font-heading text-lg font-bold tabular-nums text-ink">{formatPaise(attempt.amountPaise)}</p>
            </div>
            <p className="mt-1 text-sm text-muted">{attempt.reason}</p>
            <ul className="mt-2 space-y-1 text-sm text-ink">
              {attempt.lines.map((line) => (
                <li key={line.productId} className="flex justify-between gap-3">
                  <span>{line.quantity} × {line.productName}</span>
                  <span className="tabular-nums">{formatPaise(line.lineTotalPaise)}</span>
                </li>
              ))}
            </ul>
            <p className="mt-1 text-xs text-muted">
              {timeFormat.format(new Date(attempt.createdAt))} · includes fees
              {!attempt.expired && <> · answer by {timeFormat.format(new Date(attempt.expiresAt))}</>}
            </p>
            {!attempt.expired && (
            <div className="mt-3 flex gap-2">
              <button
                type="button"
                disabled={busyId !== null}
                onClick={() => void act(attempt, true)}
                className={`${pillButton} bg-lime text-ink`}
              >
                <Check size={16} aria-hidden="true" /> Approve
              </button>
              <button
                type="button"
                disabled={busyId !== null}
                onClick={() => void act(attempt, false)}
                className={`${pillButton} border border-line text-ink`}
              >
                <X size={16} aria-hidden="true" /> Decline
              </button>
            </div>
            )}
          </li>
        ))}
      </ul>
      {notice && <p role="status" className="mt-3 text-sm font-medium text-ink">{notice}</p>}
    </section>
  );
}

function AssistantCard({ agents, mandates }: { agents: Agent[]; mandates: Mandate[] }) {
  const router = useRouter();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const managed = agents.find((a) => a.managed && a.status === "ACTIVE");
  const hasLimits = managed ? mandates.some((m) => m.agentId === managed.agentId && m.status === "ACTIVE") : false;

  async function turnOn() {
    setBusy(true);
    setError(null);
    try {
      const agent = await enableAssistant();
      router.push(`/limits/new?agent=${encodeURIComponent(agent.agentId)}`);
    } catch (e) {
      setError(e instanceof AssistantRequestError ? e.message : message(e));
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="assistant-heading" className="rounded-[28px] bg-lime p-6 text-ink">
      <h2 id="assistant-heading" className="flex items-center gap-2 text-xs font-bold uppercase tracking-[0.13em]">
        <Sparkles size={15} aria-hidden="true" /> Limely Assistant
      </h2>
      <p className="mt-3 font-heading text-2xl font-bold tracking-tight">
        {managed && hasLimits ? "Your assistant is on." : "Let Limely shop for you."}
      </p>
      <p className="mt-2 text-sm leading-6">
        {managed && hasLimits
          ? "It can only spend within the limits above, and every payment is checked by InstantTrust."
          : "Turn it on, then approve a weekly budget and categories. It can never spend outside them."}
      </p>
      {managed && hasLimits ? (
        <Link href="/assistant" className={`${pillButton} mt-4 w-full bg-ink text-white`}>Open assistant</Link>
      ) : managed ? (
        <Link href={`/limits/new?agent=${managed.agentId}`} className={`${pillButton} mt-4 w-full bg-ink text-white`}>
          Approve limits for the assistant
        </Link>
      ) : (
        <button type="button" disabled={busy} onClick={() => void turnOn()} className={`${pillButton} mt-4 w-full bg-ink text-white`}>
          {busy ? "Turning on…" : "Turn on Limely Assistant"}
        </button>
      )}
      {error && <p role="alert" className="mt-2 text-sm font-medium text-red-800">{error}</p>}
    </section>
  );
}

function AgentsSection({ agents, onChange }: { agents: Agent[]; onChange: () => Promise<void> }) {
  const [name, setName] = useState("");
  const [publicKey, setPublicKey] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [connected, setConnected] = useState<Agent | null>(null);

  async function connect(event: React.FormEvent) {
    event.preventDefault();
    setError(null);
    if (!name.trim() || !publicKey.trim()) {
      setError("Enter a name and paste the agent’s public key.");
      return;
    }
    setBusy(true);
    try {
      const agent = await registerAgent(name.trim(), publicKey.trim());
      setConnected(agent);
      setName("");
      setPublicKey("");
      await onChange();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="agents-heading" className={card}>
      <h2 id="agents-heading" className={eyebrow}>
        <Bot size={15} aria-hidden="true" /> Agents
      </h2>
      {agents.length > 0 && (
        <ul className="mt-3 space-y-2 text-sm">
          {agents.map((agent) => (
            <AgentRow key={agent.agentId} agent={agent} onChange={onChange} />
          ))}
        </ul>
      )}
      <form onSubmit={(e) => void connect(e)} className="mt-4 space-y-3" noValidate>
        <p className="text-sm font-semibold text-ink">Developer: connect a custom agent</p>
        <p className="text-sm leading-6 text-muted">
          Paste the agent’s public key. Its private key never leaves the agent; Limely only checks its signatures.
        </p>
        <label className="block text-sm font-semibold text-ink">
          Name
          <input
            value={name}
            onChange={(e) => setName(e.target.value)}
            maxLength={60}
            placeholder="Grocery helper"
            className="mt-1 min-h-12 w-full rounded-2xl border border-line px-4 text-base font-normal text-ink placeholder:text-muted/80 focus:border-ink focus:outline-none"
          />
        </label>
        <label className="block text-sm font-semibold text-ink">
          Public key
          <textarea
            value={publicKey}
            onChange={(e) => setPublicKey(e.target.value)}
            rows={2}
            spellCheck={false}
            placeholder="MCowBQYDK2VwAyEA…"
            className="mt-1 w-full rounded-2xl border border-line px-4 py-3 font-mono text-sm font-normal text-ink placeholder:text-muted/80 focus:border-ink focus:outline-none"
          />
        </label>
        <button type="submit" disabled={busy} className={`${pillButton} bg-ink text-white`}>
          {busy ? "Connecting…" : "Connect custom agent"}
        </button>
        {error && <p role="alert" className="text-sm font-medium text-red-800">{error}</p>}
        {connected && (
          <p role="status" className="rounded-2xl bg-lime-tint p-3 text-sm text-ink">
            Connected <strong>{connected.name}</strong>. Give the agent its ID:{" "}
            <code className="break-all font-mono">{connected.agentId}</code>
          </p>
        )}
      </form>
    </section>
  );
}

function AgentRow({ agent, onChange }: { agent: Agent; onChange: () => Promise<void> }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const revoked = agent.status === "REVOKED";

  async function revoke() {
    setBusy(true);
    setError(null);
    try {
      await revokeAgent(agent.agentId);
      await onChange();
    } catch (e) {
      setError(message(e));
      setBusy(false);
    }
  }

  return (
    <li className={`rounded-2xl bg-ground px-4 py-3 ${revoked ? "opacity-70" : ""}`}>
      <div className="flex items-center justify-between gap-3">
        <div className="min-w-0">
          <p className="font-semibold text-ink">
            {agent.name}
            {agent.managed && (
              <span className="ml-2 rounded-full bg-lime-tint px-2 py-0.5 text-xs font-bold text-success">Limely Assistant</span>
            )}
            {revoked && <span className="ml-2 text-xs font-bold text-muted">Revoked</span>}
          </p>
          <p className="break-all text-xs text-muted">ID {agent.agentId}</p>
        </div>
        {!revoked && !confirming && (
          <button
            type="button"
            onClick={() => setConfirming(true)}
            className={`${pillButton} shrink-0 border border-line bg-white text-ink`}
          >
            Revoke
          </button>
        )}
      </div>
      {confirming && !revoked && (
        <div className="mt-3" role="group" aria-label={`Confirm revoking ${agent.name}`}>
          <p className="text-sm text-ink">
            Revoke {agent.name}? Its key stops working and all its limits end now. Payments waiting for you from it
            can no longer be approved.
          </p>
          <div className="mt-3 flex gap-2">
            <button type="button" disabled={busy} onClick={() => void revoke()} className={`${pillButton} bg-ink text-white`}>
              {busy ? "Revoking…" : "Yes, revoke"}
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() => setConfirming(false)}
              className={`${pillButton} border border-line bg-white text-ink`}
            >
              Keep
            </button>
          </div>
        </div>
      )}
      {error && <p role="alert" className="mt-2 text-sm font-medium text-red-800">{error}</p>}
    </li>
  );
}

function LedgerSection({ entries, verification }: { entries: LedgerEntry[]; verification: LedgerVerification }) {
  return (
    <section aria-labelledby="ledger-heading" className={card}>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 id="ledger-heading" className={eyebrow}>Activity ledger</h2>
        {verification.valid ? (
          <span className="inline-flex items-center gap-1.5 rounded-full bg-lime-tint px-3 py-1 text-xs font-bold text-success">
            <BadgeCheck size={14} aria-hidden="true" /> Chain verified
          </span>
        ) : (
          <span role="alert" className="inline-flex items-center gap-1.5 rounded-full bg-red-50 px-3 py-1 text-xs font-bold text-red-800">
            <ShieldAlert size={14} aria-hidden="true" /> Chain broken at #{verification.firstBrokenSeq}
          </span>
        )}
      </div>
      <p className="mt-2 text-sm text-muted">
        {pluralize(verification.entries, "tamper-evident entry", "tamper-evident entries")}, each linked to the one
        before by its hash.
      </p>
      {entries.length > 0 && (
        <ol className="mt-3 space-y-2 text-sm">
          {entries.map((entry) => (
            <li key={entry.seq} className="flex items-baseline justify-between gap-3">
              <span className="text-ink">
                <span className="tabular-nums text-muted">#{entry.seq}</span>{" "}
                {entry.type === "ATTEMPT_DECIDED" && decisionOf(entry.payloadJson).state === "NEEDS_USER"
                  ? "Payment needs your approval"
                  : ledgerLabel(entry.type)}
                {(entry.type === "ATTEMPT_DECIDED" || entry.type === "ATTEMPT_APPROVAL_REFUSED") &&
                  !(entry.type === "ATTEMPT_DECIDED" && decisionOf(entry.payloadJson).state === "NEEDS_USER") && (
                    <DecisionTag payloadJson={entry.payloadJson} />
                  )}
              </span>
              <span className="shrink-0 text-xs text-muted">{timeFormat.format(new Date(entry.createdAt))}</span>
            </li>
          ))}
        </ol>
      )}
    </section>
  );
}

function decisionOf(payloadJson: string): { state: string; failed: string | null } {
  try {
    const payload = JSON.parse(payloadJson) as { state?: string; failedCheck?: string | null };
    return { state: payload.state ?? "", failed: payload.failedCheck ?? null };
  } catch {
    return { state: "", failed: null };
  }
}

function DecisionTag({ payloadJson }: { payloadJson: string }) {
  const { state, failed } = decisionOf(payloadJson);
  if (state === "") return null;
  const label = state === "APPROVED" ? "approved" : state === "NEEDS_USER" ? "needs your approval" : `rejected (${failed})`;
  return <span className="text-muted">: {label}</span>;
}
