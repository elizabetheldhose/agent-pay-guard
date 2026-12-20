// Browser-side Limely Assistant API and live event stream. Same-origin /api rewrite: the HttpOnly
// session cookie and Origin header travel automatically. The backend enforces everything (scope,
// limits, payments); this module only displays and forwards. Money is integer paise.

import { useEffect, useRef, useState } from "react";
import type { TaskLimit } from "./assistant-limits";

/** STOPPED_LIMIT: a safety limit was reached (not an error); `Task.limit` says which one. */
export type TaskState = "RUNNING" | "AWAITING_USER" | "PAYING" | "DONE" | "FAILED" | "CANCELLED" | "STOPPED_LIMIT";

export interface AssistantStatus {
  enabled: boolean;
  agentId: string | null;
  mandate: { id: string; remainingThisWeekPaise: number } | null;
  /** True only in the dev profile: shows "Run demo script". */
  devDemo?: boolean;
  /** The user's one unfinished task, if any (it can be older than this tab). */
  activeTaskId?: string | null;
}

export interface EnabledAgent {
  agentId: string;
  name: string;
  status: string;
}

export interface TaskScope {
  mode: "RESTOCK_USUAL" | "SPECIFIC_ITEMS";
  requestedItems: unknown[];
  allowedCategories: string[];
  maxTotalPaise: number;
}

export interface PendingAddition {
  id: string;
  slug: string;
  name: string;
  qty: number;
  pricePaise: number;
  sellerName: string;
  state: "PENDING" | "APPROVED" | "DECLINED" | "CANCELLED";
}

/** Why the gate asked the user, from the checks it stored. sellerName is null when it is not about one seller. */
export type PaymentReasonCode = "SELLER_UNVERIFIED" | "NEW_SELLER" | "ASK_ABOVE";

export interface PaymentReason {
  code: PaymentReasonCode;
  sellerName: string | null;
  /** The cart lines (product names) this seller reason is about, from the server's stored snapshot. */
  lines?: string[];
}

/** The attempt's stored payment state, read live by the server (also what a PAYMENT event carries). */
export interface TaskPayment {
  attemptId?: string;
  gateState?: "APPROVED" | "NEEDS_USER" | "REJECTED" | "EXPIRED";
  executionState?: string | null;
  failedCheck?: string | null;
  reason?: string | null;
  amountPaise?: number;
  reasons?: PaymentReason[];
}

export interface Task {
  id: string;
  /** Optional: shown as the user bubble after a reload when the server returns it. */
  message?: string;
  state: TaskState;
  scope: TaskScope | null;
  summary: string | null;
  failReason: string | null;
  attemptId: string | null;
  /** The payment's current stored state; null when the task has no payment. */
  payment?: TaskPayment | null;
  pendingAdditions: PendingAddition[];
  /** Which safety limit stopped the task; present only when state is STOPPED_LIMIT. */
  limit?: TaskLimit | null;
}

export type AssistantEventType =
  | "STARTED"
  | "STEP"
  | "SKIPPED"
  | "REJECTED_BY_SCOPE"
  | "PENDING_ADDITION"
  | "CART_READY"
  | "PAYMENT"
  | "STATE"
  | "DONE"
  | "FAILED"
  | "CANCELLED"
  | "STOPPED_LIMIT";

export interface CartReadyLine {
  slug?: string;
  productName?: string;
  name?: string;
  quantity?: number;
  qty?: number;
  lineTotalPaise?: number;
}

/** Loose by design: the server sends a small JSON object per event; unknown fields are ignored. */
export interface AssistantEventData {
  text?: string;
  /** STEP: a second, smaller line under the text. */
  detail?: string | null;
  tool?: string;
  reason?: string;
  slug?: string;
  /** STEP: "ok" or "warn" (an ignored instruction, a skipped or blocked item). */
  status?: string;
  /** SKIPPED: the pending addition this event is about. */
  additionId?: string;
  /** SKIPPED: a product listing asked for the item (the assistant did not decide to add it). */
  suspectedInjection?: boolean;
  // PENDING_ADDITION
  id?: string;
  name?: string;
  productName?: string;
  qty?: number;
  pricePaise?: number;
  sellerName?: string;
  // CART_READY
  lines?: CartReadyLine[];
  /** Cart lines this payment does not cover (they were in the cart before the task, or added by hand). */
  leftOut?: CartReadyLine[];
  totalPaise?: number;
  // PAYMENT
  attemptId?: string;
  gateState?: "APPROVED" | "NEEDS_USER" | "REJECTED" | "EXPIRED";
  executionState?: string | null;
  failedCheck?: string | null;
  amountPaise?: number;
  /** NEEDS_USER only: one entry per reason (and seller), built by the backend from the stored ledger checks. */
  reasons?: PaymentReason[];
  // STATE / DONE / FAILED / STOPPED_LIMIT
  state?: TaskState;
  summary?: string;
  /** STOPPED_LIMIT: {limit, limitValue, observed, unit}; read with toTaskLimit. */
  limit?: unknown;
}

export interface AssistantEvent {
  seq: number;
  type: AssistantEventType;
  data: AssistantEventData;
}

export class AssistantRequestError extends Error {
  constructor(
    public readonly status: number,
    message: string,
    public readonly code?: string,
  ) {
    super(message);
    this.name = "AssistantRequestError";
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api/assistant${path}`, {
      ...init,
      credentials: "same-origin",
      cache: "no-store",
      headers: {
        Accept: "application/json",
        ...(init?.body ? { "Content-Type": "application/json" } : {}),
      },
    });
  } catch {
    throw new AssistantRequestError(0, "We couldn’t reach Limely. Check your connection and try again.");
  }
  if (!response.ok) {
    let message = "Something went wrong. Please try again.";
    let code: string | undefined;
    try {
      const problem = (await response.json()) as Record<string, unknown>;
      if (typeof problem.detail === "string") message = problem.detail;
      if (typeof problem.code === "string") code = problem.code;
    } catch {
      // Keep the generic message when the body is not problem+json.
    }
    throw new AssistantRequestError(response.status, message, code);
  }
  return response.json() as Promise<T>;
}

const post = <T>(path: string, body?: unknown) =>
  request<T>(path, { method: "POST", body: body === undefined ? undefined : JSON.stringify(body) });

export const getAssistantStatus = () => request<AssistantStatus>("/status");
export const enableAssistant = () => post<EnabledAgent>("/enable");
export const startTask = (message: string) => post<Task>("/tasks", { message });
export const startDemoTask = () => post<Task>("/tasks/dev-demo", { script: "demo" });
export const getTask = (id: string) => request<Task>(`/tasks/${encodeURIComponent(id)}`);
export const cancelTask = (id: string) => post<Task>(`/tasks/${encodeURIComponent(id)}/cancel`);
export const decideAddition = (taskId: string, additionId: string, approve: boolean) =>
  post<Task>(
    `/tasks/${encodeURIComponent(taskId)}/additions/${encodeURIComponent(additionId)}/${approve ? "approve" : "decline"}`,
  );

export const TERMINAL_STATES: ReadonlySet<TaskState> = new Set<TaskState>([
  "DONE", "FAILED", "CANCELLED", "STOPPED_LIMIT",
]);

const EVENT_TYPES: AssistantEventType[] = [
  "STARTED", "STEP", "SKIPPED", "REJECTED_BY_SCOPE", "PENDING_ADDITION",
  "CART_READY", "PAYMENT", "STATE", "DONE", "FAILED", "CANCELLED", "STOPPED_LIMIT",
];
const TERMINAL_EVENTS: ReadonlySet<AssistantEventType> = new Set<AssistantEventType>([
  "DONE", "FAILED", "CANCELLED", "STOPPED_LIMIT",
]);

const STORAGE_KEY = "limely.assistant.task";

export function rememberTask(id: string | null) {
  try {
    if (id) window.sessionStorage.setItem(STORAGE_KEY, id);
    else window.sessionStorage.removeItem(STORAGE_KEY);
  } catch {
    // Storage can be blocked; a reload then simply starts fresh.
  }
}

export function rememberedTask(): string | null {
  try {
    return window.sessionStorage.getItem(STORAGE_KEY);
  } catch {
    return null;
  }
}

/**
 * Subscribes to a task's stored + live events. The server replays everything from the start on each
 * connection, so events are de-duplicated by `seq`. The stream is closed on a terminal event; a
 * dropped connection is retried by EventSource itself (it sends Last-Event-ID).
 */
export function useTaskEvents(taskId: string | null): { events: AssistantEvent[]; finished: boolean } {
  const [state, setState] = useState<{ taskId: string | null; events: AssistantEvent[]; finished: boolean }>({
    taskId: null,
    events: [],
    finished: false,
  });
  const seen = useRef<Set<number>>(new Set());

  useEffect(() => {
    seen.current = new Set();
    if (!taskId) return;
    const source = new EventSource(`/api/assistant/tasks/${encodeURIComponent(taskId)}/events`, {
      withCredentials: true,
    });
    const handle = (type: AssistantEventType) => (message: MessageEvent<string>) => {
      const seq = Number(message.lastEventId);
      if (!Number.isFinite(seq) || seen.current.has(seq)) return;
      seen.current.add(seq);
      let data: AssistantEventData = {};
      try {
        data = JSON.parse(message.data) as AssistantEventData;
      } catch {
        // An unreadable payload still shows up as an event with no details.
      }
      const event: AssistantEvent = { seq, type, data };
      setState((prev) => {
        const base = prev.taskId === taskId ? prev : { taskId, events: [], finished: false };
        const events = [...base.events, event].sort((a, b) => a.seq - b.seq);
        return { taskId, events, finished: base.finished || TERMINAL_EVENTS.has(type) };
      });
      if (TERMINAL_EVENTS.has(type)) source.close();
    };
    for (const type of EVENT_TYPES) source.addEventListener(type, handle(type) as EventListener);
    return () => source.close();
  }, [taskId]);

  if (state.taskId !== taskId) return { events: [], finished: false };
  return { events: state.events, finished: state.finished };
}

// ---- Hosted demo: prepared scenarios instead of free text ---------------------------------------

export interface DemoScenario {
  id: string;
  label: string;
  description: string;
}

export const getDemoScenarios = () => request<DemoScenario[]>("/scenarios");
export const startScenario = (scenarioId: string) => post<Task>("/tasks/scenario", { scenarioId });
