// Payment wording for the assistant page. Everything here is a pure function of stored payment state
// (the gate decision and the execution state); nothing comes from the model's text. The backend uses the
// same sentences when it writes the task summary (PaymentText.java), so the card and the summary agree.

import type { PaymentReason } from "./assistant";

/** The stored state of one payment attempt, as the PAYMENT event and the task's `payment` field carry it. */
export interface PaymentState {
  gateState?: "APPROVED" | "NEEDS_USER" | "REJECTED" | "EXPIRED" | string | null;
  /** Only set once the gate approved: PENDING, EXECUTING, SUCCEEDED, FAILED, UNKNOWN, MANUAL_REVIEW, CANCELLED. */
  executionState?: string | null;
  failedCheck?: string | null;
  reason?: string | null;
}

export type PaymentTone = "success" | "neutral" | "amber";
export type PaymentIcon = "success" | "clock" | "warning" | "declined" | "none";

export interface PaymentStatus {
  title: string;
  text: string;
  tone: PaymentTone;
  icon: PaymentIcon;
  /** False while the payment can still change (progress, UNKNOWN, MANUAL_REVIEW, waiting for the user). */
  settled: boolean;
  /** "Nothing was charged" is only said where the state proves it. */
  nothingCharged: boolean;
}

const stripStop = (text: string) => text.replace(/[.\s]+$/, "");

/** NEEDS_USER is handled by the approval card; here it just reads as waiting. */
export function paymentStatus(state: PaymentState): PaymentStatus {
  const gate = state.gateState ?? "";
  if (gate === "EXPIRED") {
    return {
      title: "Payment expired",
      text: "You didn't answer in time. Nothing was charged.",
      tone: "amber",
      icon: "warning",
      settled: true,
      nothingCharged: true,
    };
  }
  if (gate === "REJECTED") {
    if (state.failedCheck === "USER_DECLINED") {
      return {
        title: "You declined",
        text: "You declined this payment. Nothing was charged.",
        tone: "neutral",
        icon: "declined",
        settled: true,
        nothingCharged: true,
      };
    }
    // A refused approval (price or limit changed while it waited) is a gate REJECTED too.
    const why = stripStop(
      state.reason?.trim() || `stopped by the ${state.failedCheck ?? "authorization"} check`,
    );
    return {
      title: "Payment blocked by InstantTrust",
      text: `Payment not allowed: ${why}. Nothing was charged.`,
      tone: "amber",
      icon: "warning",
      settled: true,
      nothingCharged: true,
    };
  }
  if (gate === "NEEDS_USER") {
    return {
      title: "Needs your OK",
      text: "Waiting for your OK.",
      tone: "neutral",
      icon: "none",
      settled: false,
      nothingCharged: false,
    };
  }
  switch (state.executionState ?? "") {
    case "SUCCEEDED":
      return { title: "Paid", text: "Payment complete.", tone: "success", icon: "success", settled: true, nothingCharged: false };
    case "UNKNOWN":
      return {
        title: "Confirming payment",
        text: "Confirming payment… you won't be charged twice.",
        tone: "amber",
        icon: "clock",
        settled: false,
        nothingCharged: false,
      };
    case "MANUAL_REVIEW":
      return {
        title: "Payment under review",
        text: "Payment under review. We'll update you.",
        tone: "amber",
        icon: "warning",
        settled: false,
        nothingCharged: false,
      };
    case "FAILED":
      // The only way a payment ends FAILED is a definite decline from the processor.
      return {
        title: "Payment declined",
        text: "Payment declined. Nothing was charged.",
        tone: "amber",
        icon: "warning",
        settled: true,
        nothingCharged: true,
      };
    case "CANCELLED":
      return {
        title: "Payment cancelled",
        text: "Payment cancelled. Nothing was charged.",
        tone: "amber",
        icon: "warning",
        settled: true,
        nothingCharged: true,
      };
    default:
      return { title: "Paying…", text: "Paying…", tone: "neutral", icon: "clock", settled: false, nothingCharged: false };
  }
}

/** One plain-words line per reason the gate asked the user. Seller names come from the backend, never guessed here. */
export function approvalReasons(reasons: PaymentReason[] | undefined, fallbackReason?: string | null): string[] {
  const lines = (reasons ?? []).map((reason) => {
    const seller = reason.sellerName;
    const forLines = reason.lines && reason.lines.length > 0 ? ` (${reason.lines.join(", ")})` : "";
    switch (reason.code) {
      case "SELLER_UNVERIFIED":
        return seller ? `${seller} isn't verified${forLines}` : "A seller in this cart isn't verified";
      case "NEW_SELLER":
        return seller ? `${seller} isn't in your allowed sellers${forLines}` : "A seller in this cart isn't in your allowed sellers";
      case "ASK_ABOVE":
        return "This payment is above the amount you chose to approve yourself";
      default:
        return "InstantTrust needs your OK";
    }
  });
  if (lines.length === 0 && fallbackReason) return [fallbackReason];
  return lines;
}
