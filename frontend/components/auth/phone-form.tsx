"use client";

import { useState } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { ShoppingBag } from "lucide-react";
import { useCart } from "@/components/cart/cart-provider";
import { BackLink, ErrorMessage, inputClass, primaryButtonClass } from "@/components/auth/auth-ui";
import {
  AuthRequestError,
  NATIONAL_MOBILE,
  formatCountdown,
  formatNational,
  requestOtp,
  safeNext,
  toE164,
  writePendingSignIn,
} from "@/lib/auth";
import { pluralize } from "@/lib/plural";

export function PhoneForm() {
  const router = useRouter();
  const next = safeNext(useSearchParams().get("next"));
  const { cart } = useCart();
  const [digits, setDigits] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const guestItems = cart?.itemCount ?? 0;

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    if (!NATIONAL_MOBILE.test(digits)) {
      setError("Enter a 10-digit Indian mobile number starting with 6, 7, 8 or 9.");
      return;
    }
    setError(null);
    setSubmitting(true);
    try {
      const { retryAfterSeconds } = await requestOtp(toE164(digits));
      goToVerify(retryAfterSeconds);
    } catch (failure) {
      if (failure instanceof AuthRequestError && failure.code === "otp_cooldown") {
        // A code was sent moments ago; it is still valid, so carry on to entering it.
        goToVerify(failure.retryAfterSeconds ?? 30);
        return;
      }
      setError(messageFor(failure));
      setSubmitting(false);
    }
  }

  function goToVerify(retryAfterSeconds: number) {
    writePendingSignIn({ phone: digits, resendAt: resendDeadline(retryAfterSeconds), next });
    router.push("/login/verify");
  }

  return (
    <form onSubmit={submit} noValidate className="flex flex-1 flex-col">
      <BackLink
        href={next === "/" ? "/welcome" : next.startsWith("/checkout") ? "/cart" : next}
        label="Back"
      />
      <h1 className="mt-8 font-heading text-[28px] font-bold leading-tight tracking-tight text-ink">
        What’s your phone number?
      </h1>
      <p className="mt-2 text-base leading-7 text-muted">
        We’ll text you a 6-digit code to sign in or create your account.
      </p>

      <label htmlFor="phone" className="mt-8 block text-sm font-bold text-ink">
        Mobile number
      </label>
      <div className="mt-2 flex gap-3">
        <span className="flex min-h-14 shrink-0 items-center rounded-2xl border border-line px-4 text-base font-semibold text-ink">
          <span className="sr-only">Country code </span>+91
        </span>
        <input
          id="phone"
          name="phone"
          type="tel"
          inputMode="numeric"
          autoComplete="tel-national"
          placeholder="10-digit mobile number"
          value={formatNational(digits)}
          onChange={(event) => {
            let raw = event.target.value.replace(/\D/g, "");
            // Accept a pasted +91 / 0 prefix.
            if (raw.length > 10 && raw.startsWith("91")) raw = raw.slice(2);
            if (raw.length > 10 && raw.startsWith("0")) raw = raw.slice(1);
            setDigits(raw.slice(0, 10));
            if (error) setError(null);
          }}
          aria-invalid={error ? true : undefined}
          aria-describedby={error ? "phone-error" : undefined}
          className={`${inputClass} font-heading text-xl font-semibold tracking-wide`}
        />
      </div>
      {error && <ErrorMessage id="phone-error">{error}</ErrorMessage>}

      {guestItems > 0 && (
        <p className="mt-6 flex gap-3 rounded-2xl bg-lime-tint p-4 text-sm leading-6 text-ink">
          <ShoppingBag size={20} className="mt-0.5 shrink-0 text-success" aria-hidden="true" />
          <span>
            <strong className="text-success">Your cart comes with you.</strong> The {pluralize(guestItems, "item")} you added as a guest move to your account after
            you sign in.
          </span>
        </p>
      )}

      <div className="mt-auto pt-10">
        <button type="submit" disabled={submitting} className={primaryButtonClass}>
          {submitting ? "Sending code…" : "Get OTP"}
        </button>
        <p className="mt-3 text-center text-xs text-muted">Standard SMS rates may apply.</p>
      </div>
    </form>
  );
}

/** Called only from the submit handler. */
function resendDeadline(retryAfterSeconds: number): number {
  return Date.now() + retryAfterSeconds * 1000;
}

function messageFor(failure: unknown): string {
  if (failure instanceof AuthRequestError) {
    if (failure.code === "otp_locked") {
      return `Too many wrong codes for this number. Try again in ${formatCountdown(
        failure.retryAfterSeconds ?? 900,
      )}.`;
    }
    if (failure.code === "otp_rate_limited") {
      return "Too many codes requested. Please try again later.";
    }
    if (failure.status === 400) {
      return "Enter a 10-digit Indian mobile number starting with 6, 7, 8 or 9.";
    }
    if (failure.status === 0) return failure.message;
  }
  return "We couldn’t send a code right now. Please try again.";
}
