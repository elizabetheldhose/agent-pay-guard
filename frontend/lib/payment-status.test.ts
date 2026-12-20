import { describe, expect, it } from "vitest";
import { approvalReasons, paymentStatus } from "./payment-status";

describe("paymentStatus: stored execution state to text", () => {
  it("SUCCEEDED is complete, with the success icon", () => {
    const s = paymentStatus({ gateState: "APPROVED", executionState: "SUCCEEDED" });
    expect(s.text).toBe("Payment complete.");
    expect(s.icon).toBe("success");
    expect(s.tone).toBe("success");
  });

  it("UNKNOWN says it is confirming, never failed, never success, never 'nothing was charged'", () => {
    const s = paymentStatus({ gateState: "APPROVED", executionState: "UNKNOWN" });
    expect(s.text).toBe("Confirming payment… you won't be charged twice.");
    expect(s.icon).not.toBe("success");
    expect(s.tone).not.toBe("success");
    expect(s.settled).toBe(false);
    expect(s.text.toLowerCase()).not.toContain("fail");
    expect(s.text).not.toContain("Nothing was charged");
  });

  it("MANUAL_REVIEW is amber, under review, and never says failed or nothing charged", () => {
    const s = paymentStatus({ gateState: "APPROVED", executionState: "MANUAL_REVIEW" });
    expect(s.text).toBe("Payment under review. We'll update you.");
    expect(s.tone).toBe("amber");
    expect(s.icon).not.toBe("success");
    expect(`${s.title} ${s.text}`.toLowerCase()).not.toMatch(/fail|couldn.t finish|nothing was charged/);
  });

  it("a definite processor decline says nothing was charged", () => {
    const s = paymentStatus({ gateState: "APPROVED", executionState: "FAILED" });
    expect(s.text).toBe("Payment declined. Nothing was charged.");
  });

  it("the user's own decline is worded as theirs", () => {
    const s = paymentStatus({ gateState: "REJECTED", failedCheck: "USER_DECLINED", reason: "Declined by you." });
    expect(s.text).toBe("You declined this payment. Nothing was charged.");
  });

  it("a gate rejection, including a refused approval, names the reason", () => {
    const s = paymentStatus({
      gateState: "REJECTED",
      failedCheck: "PRICE_MISMATCH",
      reason: "The price of Milk changed.",
    });
    expect(s.text).toBe("Payment not allowed: The price of Milk changed. Nothing was charged.");
  });

  it("a rejection without a reason falls back to the failed check", () => {
    const s = paymentStatus({ gateState: "REJECTED", failedCheck: "WEEKLY_LIMIT" });
    expect(s.text).toBe("Payment not allowed: stopped by the WEEKLY_LIMIT check. Nothing was charged.");
  });

  it("only states that prove it say nothing was charged", () => {
    const states = [
      { gateState: "APPROVED", executionState: "PENDING" },
      { gateState: "APPROVED", executionState: "EXECUTING" },
      { gateState: "APPROVED", executionState: "UNKNOWN" },
      { gateState: "APPROVED", executionState: "MANUAL_REVIEW" },
      { gateState: "APPROVED", executionState: "SUCCEEDED" },
    ];
    for (const state of states) {
      expect(paymentStatus(state).text, JSON.stringify(state)).not.toContain("Nothing was charged");
    }
    expect(paymentStatus({ gateState: "EXPIRED" }).text).toContain("Nothing was charged");
    expect(paymentStatus({ gateState: "APPROVED", executionState: "CANCELLED" }).text).toContain("Nothing was charged");
  });

  it("in-flight states read as paying", () => {
    expect(paymentStatus({ gateState: "APPROVED", executionState: "EXECUTING" }).text).toBe("Paying…");
    expect(paymentStatus({ gateState: "APPROVED", executionState: "PENDING" }).settled).toBe(false);
  });
});

describe("approvalReasons: plain words for each NEEDS_USER reason", () => {
  it("names the unverified seller", () => {
    expect(approvalReasons([{ code: "SELLER_UNVERIFIED", sellerName: "GreenCart" }])).toEqual([
      "GreenCart isn't verified",
    ]);
  });

  it("says which cart line each seller reason is about", () => {
    expect(
      approvalReasons([
        { code: "SELLER_UNVERIFIED", sellerName: "GreenCart Traders", lines: ["Bread"] },
        { code: "NEW_SELLER", sellerName: "GreenCart Traders", lines: ["Bread", "Jam"] },
      ]),
    ).toEqual(["GreenCart Traders isn't verified (Bread)", "GreenCart Traders isn't in your allowed sellers (Bread, Jam)"]);
  });

  it("names the seller who is not allowed", () => {
    expect(approvalReasons([{ code: "NEW_SELLER", sellerName: "Corner Shop" }])).toEqual([
      "Corner Shop isn't in your allowed sellers",
    ]);
  });

  it("shows both when both apply", () => {
    expect(
      approvalReasons([
        { code: "SELLER_UNVERIFIED", sellerName: "GreenCart" },
        { code: "NEW_SELLER", sellerName: "GreenCart" },
      ]),
    ).toEqual(["GreenCart isn't verified", "GreenCart isn't in your allowed sellers"]);
  });

  it("explains the ask-above reason without a seller", () => {
    expect(approvalReasons([{ code: "ASK_ABOVE", sellerName: null }])).toEqual([
      "This payment is above the amount you chose to approve yourself",
    ]);
  });

  it("does not invent a seller name the backend did not send", () => {
    expect(approvalReasons([{ code: "SELLER_UNVERIFIED", sellerName: null }])).toEqual([
      "A seller in this cart isn't verified",
    ]);
  });

  it("uses the backend's own sentence only when no reasons were sent (older events)", () => {
    expect(approvalReasons([], "The cart has items from a seller you have not approved.")).toEqual([
      "The cart has items from a seller you have not approved.",
    ]);
  });
});
