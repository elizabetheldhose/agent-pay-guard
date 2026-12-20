"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import Link from "next/link";
import { AlertTriangle, Check, Clock, Send, ShieldCheck, Sparkles, X } from "lucide-react";
import { formatPaise } from "@/lib/api";
import {
  AssistantRequestError,
  TERMINAL_STATES,
  cancelTask,
  decideAddition,
  getAssistantStatus,
  getDemoScenarios,
  getTask,
  rememberTask,
  startDemoTask,
  startScenario,
  startTask,
  useTaskEvents,
  type AssistantEvent,
  type AssistantStatus,
  type DemoScenario,
  type CartReadyLine,
  type Task,
  type TaskPayment,
} from "@/lib/assistant";
import { limitMessage, toTaskLimit } from "@/lib/assistant-limits";
import { useDemo } from "@/components/demo/demo-provider";
import { recoverActiveTask, restoreTask } from "@/lib/assistant-restore";
import { approvalReasons, paymentStatus, type PaymentStatus } from "@/lib/payment-status";
import { approveAttempt, declineAttempt, TrustRequestError } from "@/lib/trust";
import { pluralize } from "@/lib/plural";

// Matches docs/designs/AI assistant@2x.png: dark header with the remaining budget, the user's
// message, a "What I did" timeline, warning cards, an inline "Needs your OK" card and a composer.
// Every decision shown here was made by the backend; the page only displays events and forwards clicks.

const pill =
  "inline-flex min-h-11 items-center justify-center gap-2 rounded-full px-5 text-[15px] font-semibold focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:opacity-60";

function errorText(error: unknown) {
  return error instanceof AssistantRequestError || error instanceof TrustRequestError
    ? error.message
    : "Something went wrong. Please try again.";
}

// One amber look for every warning and block (skipped, blocked, payment held or declined).
const AMBER_CARD = "bg-[#fff4de] text-[#6b4400]";

interface Payment {
  attemptId: string | null;
  data: TaskPayment;
  status: PaymentStatus;
}

/**
 * The payment card comes from stored state only. While the task runs that is the latest PAYMENT event;
 * once the task has ended the live event stream is closed, so the server's current read of the attempt wins.
 */
function derivePayment(events: AssistantEvent[], task: Task | null): Payment | null {
  const last = [...events].reverse().find((e) => e.type === "PAYMENT");
  const ended = task !== null && TERMINAL_STATES.has(task.state);
  const data: TaskPayment | null = ended && task?.payment ? task.payment : last ? last.data : (task?.payment ?? null);
  if (!data) return null;
  return { attemptId: data.attemptId ?? null, data, status: paymentStatus(data) };
}

function lineName(line: CartReadyLine) {
  return line.productName ?? line.name ?? line.slug ?? "Item";
}

function PaymentIcon({ status }: { status: PaymentStatus }) {
  if (status.icon === "success") return <Check size={20} aria-hidden="true" />;
  if (status.icon === "clock") return <Clock size={20} aria-hidden="true" />;
  if (status.icon === "declined") return <X size={20} aria-hidden="true" />;
  if (status.icon === "warning") return <AlertTriangle size={20} aria-hidden="true" />;
  return null;
}

function ItemList({ lines }: { lines: CartReadyLine[] }) {
  if (lines.length === 0) return null;
  return (
    <ul className="mt-2 space-y-0.5 text-sm">
      {lines.map((line, i) => (
        <li key={`${line.slug ?? i}`}>
          {line.quantity ?? line.qty ?? 1} × {lineName(line)}
        </li>
      ))}
    </ul>
  );
}

function StepIcon({ warn }: { warn: boolean }) {
  return warn ? (
    <span className="flex size-8 shrink-0 items-center justify-center rounded-full bg-[#8a5a00] text-white">
      <AlertTriangle size={16} aria-label="Warning" />
    </span>
  ) : (
    <span className="flex size-8 shrink-0 items-center justify-center rounded-full bg-[#2f6b00] text-white">
      <Check size={16} aria-hidden="true" />
    </span>
  );
}

export function AssistantView() {
  const [status, setStatus] = useState<AssistantStatus | null>(null);
  const [statusError, setStatusError] = useState<string | null>(null);
  const [task, setTask] = useState<Task | null>(null);
  const [taskId, setTaskId] = useState<string | null>(null);
  const [message, setMessage] = useState("");
  const [sent, setSent] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // An existing task could not be read for now (network error or 5xx): offer a retry instead of an empty chat.
  const [restoreFailed, setRestoreFailed] = useState(false);
  const [gateNotice, setGateNotice] = useState<string | null>(null);
  // The hosted demo offers prepared scenarios instead of free text.
  const demoConfig = useDemo();
  const demo = demoConfig?.demo === true;
  const [scenarios, setScenarios] = useState<DemoScenario[]>([]);
  const endRef = useRef<HTMLDivElement>(null);
  // The fixed bottom bar (input, or the demo notice). A state ref, so it is measured whenever a bar mounts or is replaced
  // (the demo notice appears only after the demo settings load).
  const [bar, setBar] = useState<HTMLFormElement | null>(null);
  // The sticky input bar is fixed, so the content gets bottom padding of exactly the bar's height.
  const [barHeight, setBarHeight] = useState(81);

  const { events, finished } = useTaskEvents(taskId);

  useEffect(() => {
    if (!demo) return;
    let cancelled = false;
    getDemoScenarios()
      .then((list) => {
        if (!cancelled) setScenarios(list);
      })
      .catch(() => {
        if (!cancelled) setError("We couldn’t load the demo scenarios. Please reload the page.");
      });
    return () => {
      cancelled = true;
    };
  }, [demo]);

  // Just the status (after a finished task is cleared, the remaining budget and active task may have changed).
  const loadStatus = useCallback(async () => {
    try {
      setStatus(await getAssistantStatus());
      setStatusError(null);
    } catch (e) {
      setStatusError(errorText(e));
    }
  }, []);

  // Status, then the user's unfinished task: the one remembered for this tab, else the one the server says is
  // active (a new tab, a restart or cleared storage must not hide it). A reload replays its events.
  const fetchInitial = useCallback(async () => {
    let current: AssistantStatus | null = null;
    let failure: string | null = null;
    try {
      current = await getAssistantStatus();
    } catch (e) {
      failure = errorText(e);
    }
    return { status: current, statusError: failure, restored: await restoreTask(current) };
  }, []);

  const applyInitial = useCallback((initial: Awaited<ReturnType<typeof fetchInitial>>) => {
    if (initial.status) {
      setStatus(initial.status);
      setStatusError(null);
    } else {
      setStatusError(initial.statusError);
    }
    const { restored } = initial;
    if (restored.kind === "task") {
      setTask(restored.task);
      setTaskId(restored.task.id);
      setSent(restored.task.message ?? null);
    } else {
      setRestoreFailed(restored.kind === "retry");
    }
  }, []);

  useEffect(() => {
    let cancelled = false;
    fetchInitial().then((initial) => {
      if (!cancelled) applyInitial(initial);
    });
    return () => {
      cancelled = true;
    };
  }, [fetchInitial, applyInitial]);

  const retryInitial = () => {
    setRestoreFailed(false);
    void fetchInitial().then(applyInitial);
  };

  // Keep the task row (state, pending additions) in step with the event stream.
  const lastSeq = events.length ? events[events.length - 1].seq : 0;
  useEffect(() => {
    if (!taskId || lastSeq === 0) return;
    let cancelled = false;
    getTask(taskId)
      .then((t) => {
        if (!cancelled) setTask(t);
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, [taskId, lastSeq]);

  useEffect(() => {
    if (!finished) return;
    let cancelled = false;
    getAssistantStatus()
      .then((s) => {
        if (!cancelled) setStatus(s);
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, [finished]);

  useEffect(() => {
    if (!bar) return;
    const measure = () => setBarHeight(Math.ceil(bar.getBoundingClientRect().height));
    measure();
    if (typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(measure);
    observer.observe(bar);
    return () => observer.disconnect();
  }, [bar]);

  useEffect(() => {
    endRef.current?.scrollIntoView?.({ block: "end", behavior: "smooth" });
  }, [lastSeq]);

  const steps = useMemo(
    () => events.filter((e) => e.type === "STEP" || e.type === "SKIPPED" || e.type === "REJECTED_BY_SCOPE"),
    [events],
  );
  const warnings = useMemo(
    () => events.filter((e) => e.type === "SKIPPED" || e.type === "REJECTED_BY_SCOPE"),
    [events],
  );
  const cartReady = useMemo(() => [...events].reverse().find((e) => e.type === "CART_READY") ?? null, [events]);
  const payment = useMemo(() => derivePayment(events, task), [events, task]);
  const failure = useMemo(() => events.find((e) => e.type === "FAILED") ?? null, [events]);
  // A safety limit stopped the task: the server names which one, on the task or (before it loads) in the event.
  const stopLimit = useMemo(
    () => task?.limit ?? toTaskLimit(events.find((e) => e.type === "STOPPED_LIMIT")?.data.limit),
    [events, task],
  );
  // The task's own summary is rebuilt by the server from the stored payment each time it is read; the
  // summary inside the DONE event was written once at the end, so it is only a fallback.
  const finalSummary = useMemo(
    () => task?.summary ?? events.find((e) => e.type === "DONE" || e.type === "FAILED")?.data.summary ?? null,
    [events, task],
  );

  const state = task?.state ?? null;
  const active = state !== null && !TERMINAL_STATES.has(state);

  // The event stream closes when the task ends. A payment that is still confirming or under review can
  // settle later, so keep reading the task until the payment is settled.
  const watchPayment = Boolean(taskId) && state !== null && !active && payment !== null && !payment.status.settled;
  useEffect(() => {
    if (!watchPayment || !taskId) return;
    let cancelled = false;
    const timer = window.setInterval(() => {
      getTask(taskId)
        .then((t) => {
          if (!cancelled) setTask(t);
        })
        .catch(() => undefined);
    }, 5000);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [watchPayment, taskId]);

  async function begin(run: () => Promise<Task>, text: string) {
    setBusy(true);
    setError(null);
    setGateNotice(null);
    try {
      const created = await run();
      rememberTask(created.id);
      setTask(created);
      setTaskId(created.id);
      setSent(text);
      setMessage("");
    } catch (e) {
      // The server holds one unfinished task per user. If this page does not know it (another tab, cleared
      // storage), show it once, with its approval and cancel controls, instead of only an error.
      if (e instanceof AssistantRequestError && e.code === "task_in_progress") {
        const active = await recoverActiveTask();
        if (active) {
          setTask(active);
          setTaskId(active.id);
          setSent(active.message ?? null);
          return;
        }
      }
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    const text = message.trim();
    if (!text || busy || active) return;
    void begin(() => startTask(text), text);
  };

  async function additionAction(additionId: string, approve: boolean) {
    if (!taskId) return;
    setBusy(true);
    setError(null);
    try {
      setTask(await decideAddition(taskId, additionId, approve));
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  async function gateAction(attemptId: string, approve: boolean) {
    setBusy(true);
    setError(null);
    try {
      const decision = approve ? await approveAttempt(attemptId) : await declineAttempt(attemptId);
      setGateNotice(
        approve && decision.state !== "APPROVED"
          ? `Not approved: ${decision.reason ?? "a limit no longer allows it."}`
          : approve
            ? "Approved. Paying now."
            : "Declined.",
      );
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  async function cancel() {
    if (!taskId) return;
    setBusy(true);
    try {
      setTask(await cancelTask(taskId));
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  function newTask() {
    rememberTask(null);
    setTask(null);
    setTaskId(null);
    setSent(null);
    setGateNotice(null);
    setError(null);
    void loadStatus();
  }

  const remaining = status?.mandate?.remainingThisWeekPaise;
  const ready = Boolean(status?.enabled && status.mandate);
  const pendingAdditions = (task?.pendingAdditions ?? []).filter((a) => a.state === "PENDING");
  const gateWaiting = payment?.data.gateState === "NEEDS_USER" && state === "AWAITING_USER";
  const cartLines = cartReady?.data.lines ?? [];

  return (
    <div className="mx-auto flex min-h-screen w-full max-w-md flex-col bg-ground">
      <header className="flex items-center gap-4 bg-ink px-5 py-5 text-white">
        <Link
          href="/"
          aria-label="Close assistant"
          className="flex size-11 shrink-0 items-center justify-center rounded-full bg-white/15 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-lime"
        >
          <X size={20} aria-hidden="true" />
        </Link>
        <div className="min-w-0">
          <h1 className="font-heading text-xl font-bold leading-tight">Limely assistant</h1>
          <p className="flex items-center gap-1.5 text-sm font-medium text-lime">
            <ShieldCheck size={15} aria-hidden="true" />
            {ready ? (
              <span>InstantTrust on · {formatPaise(remaining ?? 0)} left this week</span>
            ) : (
              <span>InstantTrust · not set up yet</span>
            )}
          </p>
        </div>
      </header>

      <main className="flex flex-1 flex-col gap-4 px-5 pt-5" style={{ paddingBottom: barHeight }}>
        {statusError && !status && (
          <p role="alert" className="rounded-2xl bg-white p-4 text-sm text-muted">
            {statusError}{" "}
            <button type="button" onClick={retryInitial} className="font-semibold text-ink underline">
              Try again
            </button>
          </p>
        )}
        {restoreFailed && !taskId && (
          <p role="alert" className="rounded-2xl bg-white p-4 text-sm text-muted">
            We couldn’t load your current request just now.{" "}
            <button
              type="button"
              onClick={retryInitial}
              className="font-semibold text-ink underline"
            >
              Try again
            </button>
          </p>
        )}

        {status && !status.enabled && (
          <SetupCard
            title="Turn on Limely Assistant"
            body="Your assistant gets its own signing key and can only spend within limits you approve."
            cta="Go to Limits"
          />
        )}
        {status && status.enabled && !status.mandate && (
          <SetupCard
            title="Approve the assistant’s limits"
            body="No limits are active for the assistant yet. Approve a weekly budget and categories first."
            cta="Approve limits"
          />
        )}

        {!taskId && ready && !restoreFailed && demo && (
          <section className="rounded-[28px] bg-lime p-6 text-ink">
            <span className="flex size-11 items-center justify-center rounded-2xl bg-ink text-lime">
              <Sparkles size={21} aria-hidden="true" />
            </span>
            <h2 className="mt-4 font-heading text-2xl font-bold tracking-tight">Pick a scenario</h2>
            <p className="mt-2 text-sm leading-6">
              Each one is a prepared run. Every payment is still checked by InstantTrust.
            </p>
            <ul className="mt-4 space-y-3">
              {scenarios.map((scenario) => (
                <li key={scenario.id}>
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => void begin(() => startScenario(scenario.id), scenario.label)}
                    className="w-full rounded-2xl border-2 border-ink bg-transparent px-4 py-3 text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:opacity-60"
                  >
                    <span className="block font-heading text-[17px] font-bold leading-snug">{scenario.label}</span>
                    <span className="mt-0.5 block text-sm leading-5">{scenario.description}</span>
                  </button>
                </li>
              ))}
            </ul>
          </section>
        )}

        {!taskId && ready && !restoreFailed && !demo && (
          <section className="rounded-[28px] bg-lime p-6 text-ink">
            <span className="flex size-11 items-center justify-center rounded-2xl bg-ink text-lime">
              <Sparkles size={21} aria-hidden="true" />
            </span>
            <h2 className="mt-4 font-heading text-2xl font-bold tracking-tight">What should I get?</h2>
            <p className="mt-2 text-sm leading-6">
              Try “Restock my usual weekly groceries. Keep it under ₹1,000.” Every payment is checked by InstantTrust.
            </p>
            {status?.devDemo && (
              <button
                type="button"
                disabled={busy}
                onClick={() => void begin(startDemoTask, "Restock my usual groceries under ₹1,000. (demo script)")}
                className={`${pill} mt-4 border-2 border-ink bg-transparent text-ink`}
              >
                Run demo script (dev only)
              </button>
            )}
          </section>
        )}

        {sent && (
          <p className="ml-auto max-w-[88%] rounded-[22px] bg-ink px-5 py-4 text-lg leading-snug text-white">{sent}</p>
        )}

        {taskId && (
          <section aria-labelledby="steps-heading" className="rounded-[28px] bg-white p-5">
            <h2 id="steps-heading" className="text-sm font-semibold text-muted">
              What I did · {pluralize(steps.length, "step")}
              {state === "RUNNING" && <span className="ml-2 text-success">working…</span>}
            </h2>
            <ol aria-live="polite" className="mt-3 space-y-4">
              {steps.map((step, index) => {
                // Skipped and blocked items get a short amber line naming the item; the card below says why.
                const warn = step.type !== "STEP" || step.data.status === "warn";
                const title =
                  step.type === "SKIPPED"
                    ? `Skipped ${step.data.name ?? "an item"}`
                    : step.type === "REJECTED_BY_SCOPE"
                      ? `Blocked ${step.data.name ?? "a request"}`
                      : (step.data.text ?? step.data.tool ?? "Step");
                const detail = step.type === "STEP" ? (step.data.detail ?? null) : null;
                return (
                  <li key={step.seq} className="flex gap-3">
                    <div className="flex flex-col items-center">
                      <StepIcon warn={warn} />
                      {index < steps.length - 1 && <span aria-hidden="true" className="mt-1 w-0.5 flex-1 bg-line" />}
                    </div>
                    <div className="pb-1">
                      <p className="font-heading text-[17px] font-bold leading-snug text-ink">{title}</p>
                      {detail && <p className="mt-0.5 text-[15px] leading-snug text-muted">{detail}</p>}
                    </div>
                  </li>
                );
              })}
              {steps.length === 0 && <li className="text-sm text-muted">Starting…</li>}
            </ol>
          </section>
        )}

        {warnings.map((e) => {
          const addition =
            e.type === "SKIPPED" ? task?.pendingAdditions.find((a) => a.id === e.data.additionId) : undefined;
          const name = e.data.name;
          if (addition?.state === "APPROVED" || addition?.state === "DECLINED") {
            const approved = addition.state === "APPROVED";
            return (
              <div key={`w${e.seq}`} role="status" className="rounded-[22px] bg-white p-4 text-ink">
                <p className="flex items-center gap-2 font-heading font-bold">
                  {approved ? <Check size={18} aria-hidden="true" /> : <X size={18} aria-hidden="true" />}
                  {approved ? "You approved" : "You declined"}: {addition.name}
                </p>
                <p className="mt-1 text-sm leading-snug text-muted">
                  It wasn’t part of your request, and you chose {approved ? "to add it" : "not to add it"}.
                </p>
              </div>
            );
          }
          return (
            <div key={`w${e.seq}`} role="status" className="rounded-[22px] bg-[#fff4de] p-4 text-[#6b4400]">
              <p className="flex items-center gap-2 font-heading font-bold">
                <AlertTriangle size={18} aria-hidden="true" />
                {e.type === "SKIPPED"
                  ? e.data.suspectedInjection
                    ? `I didn’t add ${name ?? "an item"}`
                    : `I skipped ${name ?? "an item"}`
                  : name
                    ? `I wasn’t allowed to add ${name}`
                    : "I wasn’t allowed to do that"}
              </p>
              <p className="mt-1 text-sm leading-snug">
                {e.type === "SKIPPED" && e.data.suspectedInjection
                  ? "A product listing asked for it, not you."
                  : (e.data.reason ?? e.data.text)}
              </p>
            </div>
          );
        })}

        {pendingAdditions.map((a) => (
          <section key={a.id} aria-label="Needs your OK" className="rounded-[28px] border-2 border-ink bg-white p-4">
            <p className="flex items-center gap-2 text-sm font-bold">
              <span className="rounded-full bg-lime px-3 py-1 text-ink">Needs your OK</span>
              <span className="text-ink">Not in your request</span>
            </p>
            <p className="mt-3 font-heading text-lg font-bold text-ink">A product listing asked to add this</p>
            <p className="mt-1 text-[15px] font-semibold text-ink">
              {a.qty} × {a.name} · {formatPaise(a.pricePaise)} each · {formatPaise(a.qty * a.pricePaise)} total
            </p>
            <p className="text-sm text-muted">It wasn’t in your request. Add it anyway? From {a.sellerName}.</p>
            <div className="mt-3 grid grid-cols-2 gap-3">
              <button type="button" disabled={busy} onClick={() => void additionAction(a.id, true)} className={`${pill} bg-lime text-ink`}>
                Add it
              </button>
              <button type="button" disabled={busy} onClick={() => void additionAction(a.id, false)} className={`${pill} border-2 border-ink bg-white text-ink`}>
                Skip
              </button>
            </div>
          </section>
        ))}

        {cartReady && (
          <section aria-label="Cart ready" className="rounded-[28px] bg-white p-5">
            <p className="font-heading text-lg font-bold text-ink">Cart ready</p>
            <ul className="mt-2 space-y-1 text-sm text-ink">
              {(cartReady.data.lines ?? []).map((line, i) => (
                <li key={`${line.slug ?? i}`} className="flex justify-between gap-3">
                  <span>
                    {line.quantity ?? line.qty} × {line.productName ?? line.name ?? line.slug}
                  </span>
                  {line.lineTotalPaise !== undefined && (
                    <span className="tabular-nums">{formatPaise(line.lineTotalPaise)}</span>
                  )}
                </li>
              ))}
            </ul>
            {(cartReady.data.leftOut ?? []).length > 0 && (
              <p className="mt-2 text-sm text-ink/70">
                Your cart still has{" "}
                {(cartReady.data.leftOut ?? [])
                  .map((line) => `${(line.quantity ?? 1) > 1 ? `${line.quantity} × ` : ""}${line.name ?? line.slug}`)
                  .join(", ")}{" "}
                (not included in this payment).
              </p>
            )}
            {cartReady.data.totalPaise !== undefined && (
              <p className="mt-3 flex justify-between border-t border-line pt-3 font-semibold text-ink">
                <span>Total, with fees</span>
                <span className="tabular-nums">{formatPaise(cartReady.data.totalPaise)}</span>
              </p>
            )}
          </section>
        )}

        {gateWaiting && payment?.attemptId && (
          <section aria-label="Needs your OK" className="rounded-[28px] border-2 border-ink bg-white p-4">
            <p className="flex items-center gap-2 text-sm font-bold">
              <span className="rounded-full bg-lime px-3 py-1 text-ink">Needs your OK</span>
              <span className="text-ink">InstantTrust check</span>
            </p>
            <ul aria-label="Why InstantTrust is asking" className="mt-3 space-y-2">
              {approvalReasons(payment.data.reasons, payment.data.reason).map((line) => (
                <li key={line} className={`flex items-start gap-2 rounded-2xl p-3 text-[15px] leading-snug ${AMBER_CARD}`}>
                  <AlertTriangle size={18} aria-hidden="true" className="mt-0.5 shrink-0" />
                  <span className="font-semibold">{line}</span>
                </li>
              ))}
            </ul>
            <div className="mt-3 text-ink">
              <p className="text-sm font-semibold text-muted">
                What you would pay for{payment.data.amountPaise !== undefined ? ` · ${formatPaise(payment.data.amountPaise)}` : ""}
              </p>
              <ItemList lines={cartLines} />
            </div>
            <div className="mt-3 grid grid-cols-2 gap-3">
              <button type="button" disabled={busy} onClick={() => void gateAction(payment.attemptId as string, true)} className={`${pill} bg-lime text-ink`}>
                Approve
              </button>
              <button type="button" disabled={busy} onClick={() => void gateAction(payment.attemptId as string, false)} className={`${pill} border-2 border-ink bg-white text-ink`}>
                Decline
              </button>
            </div>
            {gateNotice && <p role="status" className="mt-2 text-sm font-medium text-ink">{gateNotice}</p>}
          </section>
        )}

        {payment && !gateWaiting && payment.data.gateState !== "NEEDS_USER" && (
          <section
            role="status"
            aria-live="polite"
            className={`rounded-[28px] p-5 ${
              payment.status.tone === "success"
                ? "bg-lime-tint text-success"
                : payment.status.tone === "amber"
                  ? AMBER_CARD
                  : "bg-white text-ink"
            }`}
          >
            <p className="flex items-center gap-2 font-heading text-lg font-bold">
              <PaymentIcon status={payment.status} /> {payment.status.title}
            </p>
            <p className="mt-1 text-[15px] leading-snug">{payment.status.text}</p>
            {payment.data.gateState === "REJECTED" && <ItemList lines={cartLines} />}
          </section>
        )}

        {(state === "DONE" || (state === "FAILED" && payment)) && finalSummary && (
          <p className="rounded-[22px] bg-white p-4 text-[15px] leading-snug text-ink">{finalSummary}</p>
        )}
        {/* A payment that is held, confirming or under review is told by the payment card, never as "couldn't finish". */}
        {(state === "FAILED" || failure) && !payment && (
          <p role="alert" className={`flex items-start gap-2 rounded-[22px] p-4 text-[15px] leading-snug ${AMBER_CARD}`}>
            <AlertTriangle size={18} aria-hidden="true" className="mt-0.5 shrink-0" />
            <span>I couldn’t finish: {failure?.data.reason ?? failure?.data.text ?? task?.failReason ?? "something went wrong."}</span>
          </p>
        )}
        {state === "CANCELLED" && (
          <p className="rounded-[22px] bg-white p-4 text-[15px] text-muted">Cancelled. Nothing was paid.</p>
        )}
        {/* A limit is not an error: say which one was reached. A payment already waiting is told by its own card. */}
        {state === "STOPPED_LIMIT" && (
          <p role="status" className={`flex items-start gap-2 rounded-[22px] p-4 text-[15px] leading-snug ${AMBER_CARD}`}>
            <Clock size={18} aria-hidden="true" className="mt-0.5 shrink-0" />
            <span>
              {limitMessage(stopLimit)}
              {!payment && " Nothing was paid."}
            </span>
          </p>
        )}

        {error && <p role="alert" className="text-sm font-medium text-[#8a1c10]">{error}</p>}

        {active && (
          <button
            type="button"
            disabled={busy || state === "PAYING"}
            onClick={() => void cancel()}
            className={`${pill} self-start border border-line bg-white text-ink`}
          >
            Cancel task
          </button>
        )}
        {taskId && !active && state !== null && (
          <button type="button" onClick={newTask} className={`${pill} self-start bg-ink text-white`}>
            Start a new request
          </button>
        )}
        <div ref={endRef} />
      </main>

      {demo ? (
        <form
          ref={setBar}
          onSubmit={(event) => event.preventDefault()}
          className="fixed inset-x-0 bottom-0 z-10 mx-auto w-full max-w-md border-t border-line bg-white px-5 pt-4 pb-[max(1rem,env(safe-area-inset-bottom))]"
        >
          <p className="text-sm leading-5 text-muted">
            {demoConfig?.videoUrl ? (
              <>
                Demo runs prepared scenarios. Watch the video to see it with a real AI model.{" "}
                <a
                  href={demoConfig.videoUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="font-semibold text-ink underline"
                >
                  Watch the video
                </a>
              </>
            ) : (
              "Demo runs prepared scenarios. A recorded run with a real AI model is coming soon."
            )}
          </p>
        </form>
      ) : (
      <form
        ref={setBar}
        onSubmit={submit}
        className="fixed inset-x-0 bottom-0 z-10 mx-auto flex w-full max-w-md items-center gap-3 border-t border-line bg-white px-5 pt-4 pb-[max(1rem,env(safe-area-inset-bottom))]"
      >
        <label htmlFor="assistant-message" className="sr-only">
          Ask the assistant
        </label>
        <input
          id="assistant-message"
          value={message}
          onChange={(e) => setMessage(e.target.value)}
          maxLength={500}
          disabled={!ready || active}
          placeholder={ready ? "Ask for anything, e.g. add curd" : "Set up the assistant first"}
          className="min-h-12 min-w-0 flex-1 rounded-full bg-ground py-3 pl-5 pr-4 text-base text-ink placeholder:text-muted focus:outline-2 focus:outline-ink disabled:opacity-60"
        />
        <button
          type="submit"
          aria-label="Send"
          disabled={!ready || active || busy || !message.trim()}
          className="flex size-12 shrink-0 items-center justify-center rounded-full bg-lime text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink disabled:opacity-50"
        >
          <Send size={20} aria-hidden="true" />
        </button>
      </form>
      )}
    </div>
  );
}

function SetupCard({ title, body, cta }: { title: string; body: string; cta: string }) {
  return (
    <section className="rounded-[28px] bg-lime p-6 text-ink">
      <span className="flex size-11 items-center justify-center rounded-2xl bg-ink text-lime">
        <Sparkles size={21} aria-hidden="true" />
      </span>
      <h2 className="mt-4 font-heading text-2xl font-bold tracking-tight">{title}</h2>
      <p className="mt-2 text-sm leading-6">{body}</p>
      <Link href="/limits" className={`${pill} mt-4 bg-ink text-white`}>
        {cta}
      </Link>
    </section>
  );
}
