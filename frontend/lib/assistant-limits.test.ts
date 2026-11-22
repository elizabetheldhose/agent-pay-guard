import { describe, expect, it } from "vitest";
import { TERMINAL_STATES } from "./assistant";
import { limitMessage, toTaskLimit, type TaskLimit } from "./assistant-limits";

const limit = (kind: TaskLimit["kind"], limitValue: number, observed = limitValue, unit = ""): TaskLimit => ({
  kind,
  limitValue,
  observed,
  unit,
});

describe("limitMessage", () => {
  it("names the model-step limit", () => {
    expect(limitMessage(limit("CALLS", 12, 12, "calls"))).toBe(
      "I reached my limit of 12 steps for one request, so I stopped.",
    );
  });

  it("names the time limit in seconds", () => {
    expect(limitMessage(limit("TIME", 90, 100, "seconds"))).toBe("This took longer than 90 seconds, so I stopped.");
    expect(limitMessage(limit("TIME", 1, 2, "seconds"))).toContain("1 second,");
  });

  it("names the payment limit", () => {
    expect(limitMessage(limit("PAYMENTS", 1, 1, "requests"))).toBe(
      "I can only ask for 1 payment per request, so I stopped.",
    );
    expect(limitMessage(limit("PAYMENTS", 2))).toContain("2 payments");
  });

  it("explains the text limit without a number the user could not use", () => {
    const text = limitMessage(limit("TOKENS", 60000, 61000, "tokens"));
    expect(text).toContain("amount of text");
    expect(text).not.toContain("60000");
  });

  it("says the daily budget was reached and to try tomorrow", () => {
    const text = limitMessage(limit("DAILY_BUDGET", 2_000_000, 2_000_100, "micro_usd"));
    expect(text).toContain("daily usage limit");
    expect(text).toContain("tomorrow");
    expect(text).not.toContain("2000000");
  });

  it("gives every limit a different message, none of them a generic error", () => {
    const kinds = ["CALLS", "TOKENS", "TIME", "PAYMENTS", "DAILY_BUDGET"] as const;
    const texts = kinds.map((k) => limitMessage(limit(k, 3)));
    expect(new Set(texts).size).toBe(kinds.length);
    for (const text of texts) expect(text.toLowerCase()).not.toMatch(/went wrong|couldn.t finish|error/);
  });

  it("still says it was a limit when the limit is unknown", () => {
    expect(limitMessage(null)).toContain("safety limits");
  });
});

describe("toTaskLimit", () => {
  it("reads the task's shape", () => {
    expect(toTaskLimit({ kind: "TIME", limitValue: 90, observed: 100, unit: "seconds" })).toEqual(
      limit("TIME", 90, 100, "seconds"),
    );
  });

  it("reads the stream event's shape", () => {
    expect(toTaskLimit({ limit: "CALLS", limitValue: 12, observed: 12, unit: "calls" })).toEqual(
      limit("CALLS", 12, 12, "calls"),
    );
  });

  it("ignores anything that is not a known limit", () => {
    expect(toTaskLimit(null)).toBeNull();
    expect(toTaskLimit(undefined)).toBeNull();
    expect(toTaskLimit("TIME")).toBeNull();
    expect(toTaskLimit({ kind: "SOMETHING_NEW", limitValue: 1 })).toBeNull();
  });
});

describe("task states", () => {
  it("treats STOPPED_LIMIT as a finished task", () => {
    expect(TERMINAL_STATES.has("STOPPED_LIMIT")).toBe(true);
    expect(TERMINAL_STATES.has("RUNNING")).toBe(false);
  });
});
