// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import {
  checkoutKey,
  checkoutPhase,
  endCheckoutAttempt,
  isSettled,
  pollDelayMs,
  rememberedPayment,
  rememberPayment,
} from "@/lib/checkout";
import type { ExecutionState } from "@/lib/trust";

beforeEach(() => window.sessionStorage.clear());
afterEach(() => window.sessionStorage.clear());

describe("checkoutPhase", () => {
  it.each<[ExecutionState, string]>([
    ["PENDING", "paying"],
    ["EXECUTING", "paying"],
    ["UNKNOWN", "confirming"],
    ["MANUAL_REVIEW", "review"],
    ["SUCCEEDED", "succeeded"],
    ["FAILED", "failed"],
    ["CANCELLED", "failed"],
  ])("%s is %s", (state, phase) => {
    expect(checkoutPhase(state)).toBe(phase);
  });

  it("only SUCCEEDED and FAILED are settled, so UNKNOWN and review keep the page waiting", () => {
    expect(isSettled("succeeded")).toBe(true);
    expect(isSettled("failed")).toBe(true);
    expect(isSettled("paying")).toBe(false);
    expect(isSettled("confirming")).toBe(false);
    expect(isSettled("review")).toBe(false);
  });
});

describe("the checkout key", () => {
  it("is one key per attempt: asking again, or refreshing, gives the same key", () => {
    const first = checkoutKey();
    expect(checkoutKey()).toBe(first);
    expect(first).toMatch(/^[0-9a-f-]{36}$/);
  });

  it("a new attempt gets a new key, and forgets the old payment", () => {
    const first = checkoutKey();
    rememberPayment("payment-1");
    expect(rememberedPayment()).toBe("payment-1");

    endCheckoutAttempt();

    expect(rememberedPayment()).toBeNull();
    expect(checkoutKey()).not.toBe(first);
  });

  it("still gives a usable key when storage is unavailable", () => {
    const original = Object.getOwnPropertyDescriptor(window, "sessionStorage")!;
    Object.defineProperty(window, "sessionStorage", {
      configurable: true,
      get() {
        throw new Error("blocked");
      },
    });
    try {
      expect(checkoutKey()).toMatch(/^[0-9a-f-]{36}$/);
      expect(rememberedPayment()).toBeNull();
      expect(() => rememberPayment("x")).not.toThrow();
      expect(() => endCheckoutAttempt()).not.toThrow();
    } finally {
      Object.defineProperty(window, "sessionStorage", original);
    }
  });
});

describe("pollDelayMs", () => {
  it("starts quick and calms down", () => {
    expect(pollDelayMs(1)).toBe(1000);
    expect(pollDelayMs(15)).toBe(3000);
    expect(pollDelayMs(100)).toBe(8000);
  });
});
