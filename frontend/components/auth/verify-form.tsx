"use client";

import { use, useCallback, useEffect, useRef, useState } from "react";
import { browser } from "react-dom";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { Shield } from "lucide-react";
import { useAuth } from "@/components/auth/auth-provider";
import { useCart } from "@/components/cart/cart-provider";
import { OtpInput } from "@/components/auth/otp-input";
import { BackLink, ErrorMessage, primaryButtonClass } from "@/components/auth/auth-ui";
import {
  AuthRequestError,
  CART_MERGE_KEY,
  clearPendingSignIn,
  formatCountdown,
  formatNational,
  loginHref,
  readPendingSignIn,
  requestOtp,
  toE164,
  verifyOtp,
  writePendingSignIn,
  type PendingSignIn,
} from "@/lib/auth";
import { pluralize } from "@/lib/plural";

const GENERIC_ERROR = "That code didn’t work. Check it and try again, or request a new one.";

/** Ticks once a second; returns whole seconds left until `until` (epoch ms). */
function useSecondsUntil(until: number | null): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (until === null || until <= Date.now()) return;
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [until]);
  return until === null ? 0 : Math.max(0, Math.ceil((until - now) / 1000));
}

export function VerifyForm() {
  use(browser("The phone number being verified is kept in sessionStorage."));
  const [pending, setPending] = useState<PendingSignIn | null>(readPendingSignIn);
  const router = useRouter();

  useEffect(() => {
    if (!pending) router.replace("/login");
  }, [pending, router]);

  if (!pending) return null;
  return <VerifyCode pending={pending} onPendingChange={setPending} />;
}

function VerifyCode({
  pending,
  onPendingChange,
}: {
  pending: PendingSignIn;
  onPendingChange: (pending: PendingSignIn) => void;
}) {
  const router = useRouter();
  const { setUser } = useAuth();
  const { reload: reloadCart } = useCart();
  const [code, setCode] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [lockedUntil, setLockedUntil] = useState<number | null>(null);
  const inFlight = useRef(false);

  const resendIn = useSecondsUntil(pending.resendAt);
  const lockSeconds = useSecondsUntil(lockedUntil);
  const locked = lockedUntil !== null && lockSeconds > 0;
  const phone = toE164(pending.phone);

  const submit = useCallback(
    async (value: string) => {
      if (inFlight.current || locked) return;
      if (!/^\d{6}$/.test(value)) {
        setError("Enter all 6 digits of the code.");
        return;
      }
      inFlight.current = true;
      setSubmitting(true);
      setError(null);
      setNotice(null);
      try {
        const result = await verifyOtp(phone, value);
        clearPendingSignIn();
        setUser(result.user);
        await reloadCart();
        if (result.cartMerge.merged) {
          try {
            sessionStorage.setItem(CART_MERGE_KEY, JSON.stringify(result.cartMerge));
          } catch {
            // The cart still shows the merged lines; only the notice is lost.
          }
        }
        // Merged carts are reviewed on /cart before going anywhere else (e.g. checkout).
        const destination = result.cartMerge.merged ? "/cart" : pending.next;
        if (result.isNewUser || !result.user.name) {
          router.replace(`/onboarding/profile?next=${encodeURIComponent(destination)}`);
        } else {
          router.replace(destination);
        }
      } catch (failure) {
        setCode("");
        if (failure instanceof AuthRequestError && failure.code === "otp_locked") {
          setLockedUntil(Date.now() + (failure.retryAfterSeconds ?? 900) * 1000);
          setError(null);
        } else if (failure instanceof AuthRequestError && failure.status === 400) {
          const left = failure.attemptsRemaining;
          setError(
            left !== undefined
              ? `${GENERIC_ERROR} ${pluralize(left, "try", "tries")} left.`
              : GENERIC_ERROR,
          );
        } else if (failure instanceof AuthRequestError && failure.status === 0) {
          setError(failure.message);
        } else {
          setError("We couldn’t check the code right now. Please try again.");
        }
        setSubmitting(false);
        inFlight.current = false;
      }
    },
    [locked, phone, pending.next, reloadCart, router, setUser],
  );

  async function resend() {
    setError(null);
    setNotice(null);
    try {
      const { retryAfterSeconds } = await requestOtp(phone);
      const next = { ...pending, resendAt: Date.now() + retryAfterSeconds * 1000 };
      writePendingSignIn(next);
      onPendingChange(next);
      setCode("");
      setNotice("We sent a new code.");
    } catch (failure) {
      if (failure instanceof AuthRequestError && failure.code === "otp_locked") {
        setLockedUntil(Date.now() + (failure.retryAfterSeconds ?? 900) * 1000);
      } else if (failure instanceof AuthRequestError && failure.retryAfterSeconds) {
        const next = { ...pending, resendAt: Date.now() + failure.retryAfterSeconds * 1000 };
        onPendingChange(next);
        setError(
          failure.code === "otp_rate_limited"
            ? "Too many codes requested. Please try again later."
            : "Please wait a moment before requesting another code.",
        );
      } else {
        setError("We couldn’t send a new code right now. Please try again.");
      }
    }
  }

  return (
    <form
      noValidate
      onSubmit={(event) => {
        event.preventDefault();
        void submit(code);
      }}
      className="flex flex-1 flex-col"
    >
      <BackLink href={loginHref(pending.next)} label="Back to phone number" />
      <h1 className="mt-8 font-heading text-[28px] font-bold leading-tight tracking-tight text-ink">
        Enter the code
      </h1>
      <p className="mt-2 text-base leading-7 text-muted">
        Sent by SMS to +91 {formatNational(pending.phone)}.{" "}
        <Link
          href={loginHref(pending.next)}
          className="inline-flex min-h-11 items-center font-bold text-ink underline underline-offset-2"
        >
          Edit number
        </Link>
      </p>

      <div className="mt-6">
        <OtpInput
          value={code}
          onChange={(value) => {
            setCode(value);
            if (error) setError(null);
          }}
          onComplete={(value) => void submit(value)}
          disabled={submitting || locked}
          invalid={Boolean(error)}
          describedBy={error ? "otp-error" : undefined}
        />
      </div>

      {locked ? (
        <div role="alert" className="mt-5 rounded-2xl border border-red-200 bg-red-50 p-4 text-sm leading-6 text-red-900">
          <p className="font-bold">Sign-in paused for this number</p>
          <p>
            Too many wrong codes. For your security you can try again in{" "}
            <span className="font-semibold tabular-nums">{formatCountdown(lockSeconds)}</span>.
          </p>
          <Link href={loginHref(pending.next)} className="mt-1 inline-flex min-h-11 items-center font-bold underline">
            Use a different number
          </Link>
        </div>
      ) : (
        <>
          {error && <ErrorMessage id="otp-error">{error}</ErrorMessage>}
          <div className="mt-4 flex min-h-11 items-center justify-between text-sm">
            <span className="text-muted">Didn’t get it?</span>
            {resendIn > 0 ? (
              <span className="font-semibold tabular-nums text-muted" aria-live="off">
                Resend in {formatCountdown(resendIn)}
              </span>
            ) : (
              <button
                type="button"
                onClick={() => void resend()}
                className="inline-flex min-h-11 items-center rounded-full px-2 font-bold text-ink underline underline-offset-2 focus-visible:outline-2 focus-visible:outline-ink"
              >
                Resend code
              </button>
            )}
          </div>
          <p role="status" className="sr-only">
            {resendIn === 0 ? "You can request a new code now." : ""}
          </p>
          {notice && (
            <p role="status" className="mt-1 text-sm font-medium text-success">
              {notice}
            </p>
          )}
        </>
      )}

      <p className="mt-6 flex gap-3 rounded-2xl bg-ground p-4 text-sm leading-6 text-muted">
        <Shield size={20} className="mt-0.5 shrink-0 text-ink" aria-hidden="true" />
        Never share this code. Limely will never call or message you to ask for it. The code
        expires in 5 minutes, and after 5 wrong tries we pause sign-in for 15 minutes.
      </p>

      <div className="mt-auto pt-10">
        <button type="submit" disabled={submitting || locked || code.length !== 6} className={primaryButtonClass}>
          {submitting ? "Checking…" : "Verify and continue"}
        </button>
      </div>
    </form>
  );
}
