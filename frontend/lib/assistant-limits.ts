// What to tell the user when the assistant stopped because it reached a safety limit (task state
// STOPPED_LIMIT). The backend names which limit; this only words it. A limit is not an error: nothing
// went wrong, the assistant simply is not allowed to do more.

export type LimitKind = "CALLS" | "TOKENS" | "TIME" | "PAYMENTS" | "DAILY_BUDGET";

export interface TaskLimit {
  kind: LimitKind;
  /** The configured limit, in `unit`. */
  limitValue: number;
  /** What was measured when the task was stopped, in `unit`. */
  observed: number;
  /** calls, tokens, seconds, requests or micro_usd. */
  unit: string;
}

const KINDS: ReadonlySet<string> = new Set(["CALLS", "TOKENS", "TIME", "PAYMENTS", "DAILY_BUDGET"]);

/**
 * The STOPPED_LIMIT stream event carries the limit as {limit, limitValue, observed, unit}; the task carries
 * it as {kind, ...}. Either becomes a TaskLimit; anything unreadable becomes null.
 */
export function toTaskLimit(raw: unknown): TaskLimit | null {
  if (typeof raw !== "object" || raw === null) return null;
  const r = raw as Record<string, unknown>;
  const kind = typeof r.kind === "string" ? r.kind : typeof r.limit === "string" ? r.limit : null;
  if (kind === null || !KINDS.has(kind)) return null;
  return {
    kind: kind as LimitKind,
    limitValue: typeof r.limitValue === "number" ? r.limitValue : 0,
    observed: typeof r.observed === "number" ? r.observed : 0,
    unit: typeof r.unit === "string" ? r.unit : "",
  };
}

function plural(count: number, one: string, many: string) {
  return count === 1 ? one : many;
}

/** A clear sentence saying which limit was reached, never a generic error. */
export function limitMessage(limit: TaskLimit | null): string {
  if (limit === null) return "I reached one of my safety limits for a single request, so I stopped.";
  switch (limit.kind) {
    case "CALLS":
      return `I reached my limit of ${limit.limitValue} ${plural(limit.limitValue, "step", "steps")} for one request, so I stopped.`;
    case "TOKENS":
      return "This request needed more than the amount of text I’m allowed to work through for one request, so I stopped.";
    case "TIME":
      return `This took longer than ${limit.limitValue} ${plural(limit.limitValue, "second", "seconds")}, so I stopped.`;
    case "PAYMENTS":
      return `I can only ask for ${limit.limitValue} ${plural(limit.limitValue, "payment", "payments")} per request, so I stopped.`;
    case "DAILY_BUDGET":
      return "The assistant has reached its daily usage limit. Please try again tomorrow.";
  }
}
