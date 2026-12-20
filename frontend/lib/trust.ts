// Browser-side InstantTrust API (limits, agents, payments waiting for the user, ledger).
// Same-origin /api rewrite: the HttpOnly session cookie and the Origin header travel automatically.
// Every security decision is made by the backend; this module only displays and forwards.

export interface Agent {
  agentId: string;
  name: string;
  status: "ACTIVE" | "REVOKED";
  publicKeySha256: string;
  createdAt: string;
  revokedAt: string | null;
  /** True for the built-in Limely Assistant agent (absent on older backends). */
  managed?: boolean;
}

export interface Seller {
  id: number;
  name: string;
  verified: boolean;
}

export interface Week {
  periodStart: string;
  spentPaise: number;
  remainingPaise: number;
}

export interface Mandate {
  id: string;
  agentId: string;
  agentName: string;
  status: "ACTIVE" | "REVOKED" | "EXPIRED";
  currency: "INR";
  weeklyLimitPaise: number;
  perOrderLimitPaise: number;
  askAbovePaise: number;
  allowedCategories: string[];
  allowedSellerIds: number[];
  newSellerRequiresApproval: boolean;
  validFrom: string;
  validUntil: string;
  approvedAt: string;
  revokedAt: string | null;
  consentText: string;
  consentHash: string;
  thisWeek: Week;
}

export interface MandateTerms {
  agentId: string;
  weeklyLimitPaise: number;
  perOrderLimitPaise: number;
  askAbovePaise: number;
  allowedCategories: string[];
  allowedSellerIds: number[];
  newSellerRequiresApproval: boolean;
  validityDays: 7 | 30;
}

export interface ConsentPreview {
  consentText: string;
  consentHash: string;
}

export interface SnapshotLine {
  productId: number;
  productSlug: string;
  productName: string;
  sellerId: number;
  categorySlug: string;
  quantity: number;
  unitPricePaise: number;
  lineTotalPaise: number;
}

export interface PendingAttempt {
  attemptId: string;
  mandateId: string;
  agentName: string;
  amountPaise: number;
  /** EXPIRED once 24 hours passed without an answer; it can no longer be approved. */
  state: "NEEDS_USER" | "EXPIRED";
  expired: boolean;
  /** SELLER_UNVERIFIED: a seller is not verified on the platform. NEW_SELLER: a seller is not in this mandate's allowlist. */
  failedCheck: "SELLER_UNVERIFIED" | "NEW_SELLER" | "ASK_ABOVE" | "EXPIRED";
  reason: string;
  lines: SnapshotLine[];
  createdAt: string;
  expiresAt: string;
}

export interface AttemptDecision {
  attemptId: string | null;
  state: "APPROVED" | "NEEDS_USER" | "REJECTED" | "EXPIRED";
  failedCheck: string | null;
  reason: string | null;
  remainingThisWeekPaise: number | null;
}

/**
 * What happened to the money of an approved attempt. PENDING and EXECUTING are "Paying…";
 * UNKNOWN means the processor has not answered yet and the backend is asking again.
 */
export type ExecutionState =
  | "PENDING"
  | "EXECUTING"
  | "SUCCEEDED"
  | "FAILED"
  | "UNKNOWN"
  | "MANUAL_REVIEW"
  | "CANCELLED";

export interface Payment {
  attemptId: string;
  agentName: string;
  amountPaise: number;
  executionState: ExecutionState;
  /** The week (Monday, IST) whose budget was reserved; FAILED and CANCELLED return it there. */
  reservedPeriodStart: string;
  createdAt: string;
  executedAt: string | null;
}

export interface LedgerEntry {
  seq: number;
  type: string;
  payloadJson: string;
  hash: string;
  createdAt: string;
}

export interface LedgerVerification {
  valid: boolean;
  entries: number;
  firstBrokenSeq: number | null;
}

export class TrustRequestError extends Error {
  constructor(
    public readonly status: number,
    message: string,
    public readonly code?: string,
  ) {
    super(message);
    this.name = "TrustRequestError";
  }
}

async function trustRequest<T>(path: string, init?: RequestInit): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api/trust${path}`, {
      ...init,
      credentials: "same-origin",
      cache: "no-store",
      headers: {
        Accept: "application/json",
        ...(init?.body ? { "Content-Type": "application/json" } : {}),
      },
    });
  } catch {
    throw new TrustRequestError(0, "We couldn’t reach Limely. Check your connection and try again.");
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
    throw new TrustRequestError(response.status, message, code);
  }
  return response.json() as Promise<T>;
}

const post = <T>(path: string, body?: unknown) =>
  trustRequest<T>(path, { method: "POST", body: body === undefined ? undefined : JSON.stringify(body) });

export const listAgents = () => trustRequest<Agent[]>("/agents");
export const registerAgent = (name: string, publicKey: string) => post<Agent>("/agents", { name, publicKey });
export const revokeAgent = (id: string) => post<Agent>(`/agents/${encodeURIComponent(id)}/revoke`);
export const listSellers = () => trustRequest<Seller[]>("/sellers");

export const listMandates = () => trustRequest<Mandate[]>("/mandates");
export const previewMandate = (terms: MandateTerms) => post<ConsentPreview>("/mandates/preview", terms);
export const createMandate = (terms: MandateTerms, consentHash: string) =>
  post<Mandate>("/mandates", { ...terms, consentHash });
export const revokeMandate = (id: string) => post<Mandate>(`/mandates/${encodeURIComponent(id)}/revoke`);

export const listPending = () => trustRequest<PendingAttempt[]>("/attempts?state=NEEDS_USER");
export const approveAttempt = (id: string) => post<AttemptDecision>(`/attempts/${encodeURIComponent(id)}/approve`);
export const declineAttempt = (id: string) => post<AttemptDecision>(`/attempts/${encodeURIComponent(id)}/decline`);

export const listPayments = (limit = 20) => trustRequest<Payment[]>(`/payments?limit=${limit}`);
export const listLedger = (limit = 10) => trustRequest<LedgerEntry[]>(`/ledger?limit=${limit}`);
export const verifyLedger = () => trustRequest<LedgerVerification>("/ledger/verify");

/** Whole rupees typed by the user → paise. Returns null for anything but a positive whole number. */
export function rupeesToPaise(input: string): number | null {
  const trimmed = input.trim().replace(/,/g, "");
  if (!/^\d{1,7}$/.test(trimmed)) return null;
  const rupees = Number(trimmed);
  return rupees > 0 ? rupees * 100 : null;
}

export const LEDGER_LABELS: Record<string, string> = {
  AGENT_REGISTERED: "Agent connected",
  AGENT_REVOKED: "Agent revoked",
  MANDATE_CREATED: "Limits approved",
  MANDATE_REVOKED: "Limits revoked",
  ATTEMPT_DECIDED: "Payment decided",
  ATTEMPT_USER_APPROVED: "You approved a payment",
  ATTEMPT_USER_DECLINED: "You declined a payment",
  ATTEMPT_APPROVAL_REFUSED: "Your approval was refused, nothing was paid",
  ATTEMPT_EXPIRED: "Payment request expired",
  CHECKOUT_STARTED: "You started checkout",
  PAYMENT_EXECUTING: "Payment started",
  PAYMENT_SUCCEEDED: "Payment succeeded",
  PAYMENT_FAILED: "Payment failed, nothing charged",
  PAYMENT_UNKNOWN: "Payment status unknown, checking",
  PAYMENT_RECONCILED: "Payment checked with the bank",
  PAYMENT_MANUAL_REVIEW: "Payment needs review",
  PAYMENT_MANUAL_RESOLVED: "Payment review settled",
  PAYMENT_CART_CLEARED: "Paid items taken out of your cart",
  PAYMENT_CANCELLED: "Payment cancelled, budget returned",
  TASK_STARTED: "Assistant task started",
  TASK_FINISHED: "Assistant task finished",
  TOOL_REJECTED: "Assistant skipped a step it wasn’t allowed to do",
  ASSISTANT_LIMIT_REACHED: "Assistant stopped at a safety limit",
  PENDING_ADDITION_CREATED: "Waiting for your OK on an extra item",
  PENDING_ADDITION_APPROVED: "You approved the extra item",
  PENDING_ADDITION_DECLINED: "You declined the extra item",
};

/** Plain wording for a ledger event type; an unknown type shows as readable words, never the raw code. */
export function ledgerLabel(type: string): string {
  const known = LEDGER_LABELS[type];
  if (known) return known;
  const words = type.toLowerCase().replace(/_+/g, " ").trim();
  return words ? words.charAt(0).toUpperCase() + words.slice(1) : "Activity";
}

/** Payments the backend is still working on; the Limits page keeps refreshing while any exist. */
export const ACTIVE_PAYMENT_STATES: ReadonlySet<ExecutionState> = new Set<ExecutionState>([
  "PENDING",
  "EXECUTING",
  "UNKNOWN",
]);
