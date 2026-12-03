// Browser-side auth and profile API. Requests go to the same-origin /api rewrite so the
// HttpOnly limely_sid cookie is sent and replaced automatically; the browser adds the Origin
// header the backend checks on POST/PATCH.

export type AddressLabel = "HOME" | "WORK" | "OTHER";

export interface Address {
  id: number;
  label: AddressLabel;
  line1: string;
  city: string;
  pincode: string;
}

export interface User {
  id: number;
  /** Always masked by the server, e.g. +91•••••22107. Null for a demo user, who has no phone number. */
  phoneMasked: string | null;
  name: string | null;
  email: string | null;
  addresses: Address[];
}

export interface CartMerge {
  merged: boolean;
  linesAdded: number;
  linesCapped: number;
}

export interface SignInResult {
  user: User;
  isNewUser: boolean;
  cartMerge: CartMerge;
}

export type AuthErrorCode = "otp_locked" | "otp_cooldown" | "otp_rate_limited";

export class AuthRequestError extends Error {
  constructor(
    public readonly status: number,
    message: string,
    public readonly code?: AuthErrorCode,
    public readonly retryAfterSeconds?: number,
    public readonly attemptsRemaining?: number,
  ) {
    super(message);
    this.name = "AuthRequestError";
  }
}

export async function authRequest<T>(
  path: string,
  init?: RequestInit,
): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api${path}`, {
      ...init,
      credentials: "same-origin",
      cache: "no-store",
      headers: {
        Accept: "application/json",
        ...(init?.body ? { "Content-Type": "application/json" } : {}),
      },
    });
  } catch {
    throw new AuthRequestError(
      0,
      "We couldn’t reach Limely. Check your connection and try again.",
    );
  }

  if (!response.ok) {
    let message = "Something went wrong. Please try again.";
    let code: AuthErrorCode | undefined;
    let retryAfterSeconds: number | undefined;
    let attemptsRemaining: number | undefined;
    try {
      const problem = (await response.json()) as Record<string, unknown>;
      if (typeof problem.detail === "string") message = problem.detail;
      if (typeof problem.code === "string") code = problem.code as AuthErrorCode;
      if (typeof problem.retryAfterSeconds === "number")
        retryAfterSeconds = problem.retryAfterSeconds;
      if (typeof problem.attemptsRemaining === "number")
        attemptsRemaining = problem.attemptsRemaining;
    } catch {
      // Keep the generic message when the body is not problem+json.
    }
    if (retryAfterSeconds === undefined) {
      const header = Number(response.headers.get("Retry-After"));
      if (Number.isFinite(header) && header > 0) retryAfterSeconds = header;
    }
    throw new AuthRequestError(
      response.status,
      message,
      code,
      retryAfterSeconds,
      attemptsRemaining,
    );
  }
  if (response.status === 204) return undefined as T;
  return response.json() as Promise<T>;
}

export function requestOtp(phone: string) {
  return authRequest<{ retryAfterSeconds: number }>("/auth/otp/request", {
    method: "POST",
    body: JSON.stringify({ phone }),
  });
}

export function verifyOtp(phone: string, code: string) {
  return authRequest<SignInResult>("/auth/otp/verify", {
    method: "POST",
    body: JSON.stringify({ phone, code }),
  });
}

export function logout() {
  return authRequest<void>("/auth/logout", { method: "POST" });
}

/** The signed-in user, or null for a guest. */
export async function fetchMe(): Promise<User | null> {
  try {
    return await authRequest<User>("/me");
  } catch (error) {
    if (error instanceof AuthRequestError && error.status === 401) return null;
    throw error;
  }
}

export function updateProfile(name: string, email: string) {
  return authRequest<User>("/me", {
    method: "PATCH",
    body: JSON.stringify({ name, email: email.trim() === "" ? null : email }),
  });
}

export function addAddress(address: Omit<Address, "id">) {
  return authRequest<Address>("/me/addresses", {
    method: "POST",
    body: JSON.stringify(address),
  });
}

// ---- Helpers shared by the sign-in pages ------------------------------------------------

/** Ten digits starting 6-9 (the part after +91). */
export const NATIONAL_MOBILE = /^[6-9]\d{9}$/;

export function toE164(national: string): string {
  return `+91${national}`;
}

/** "9845122107" → "98451 22107" */
export function formatNational(digits: string): string {
  return digits.length > 5 ? `${digits.slice(0, 5)} ${digits.slice(5)}` : digits;
}

/**
 * Only same-site relative paths are accepted as a post-sign-in destination, so ?next= cannot
 * send anyone to another site.
 */
export function safeNext(next: string | null | undefined, fallback = "/"): string {
  if (!next || !next.startsWith("/") || next.startsWith("//") || next.startsWith("/\\")) {
    return fallback;
  }
  try {
    const base = "http://limely.invalid";
    const url = new URL(next, base);
    if (url.origin !== base) return fallback;
    return `${url.pathname}${url.search}${url.hash}`;
  } catch {
    return fallback;
  }
}

export function loginHref(next: string): string {
  return `/login?next=${encodeURIComponent(next)}`;
}

/** sessionStorage keys. The phone stays out of URLs (history, logs). */
export const PENDING_SIGN_IN_KEY = "limely.pendingSignIn";
export const CART_MERGE_KEY = "limely.cartMerge";

export interface PendingSignIn {
  /** National digits, without +91. */
  phone: string;
  /** Epoch ms when another code may be requested. */
  resendAt: number;
  next: string;
}

export function readPendingSignIn(): PendingSignIn | null {
  try {
    const raw = sessionStorage.getItem(PENDING_SIGN_IN_KEY);
    if (!raw) return null;
    const value = JSON.parse(raw) as Partial<PendingSignIn>;
    if (
      typeof value.phone !== "string" ||
      !NATIONAL_MOBILE.test(value.phone) ||
      typeof value.resendAt !== "number"
    ) {
      return null;
    }
    return { phone: value.phone, resendAt: value.resendAt, next: safeNext(value.next) };
  } catch {
    return null;
  }
}

export function writePendingSignIn(pending: PendingSignIn) {
  try {
    sessionStorage.setItem(PENDING_SIGN_IN_KEY, JSON.stringify(pending));
  } catch {
    // Private mode without storage: the verify page sends the user back to /login.
  }
}

export function clearPendingSignIn() {
  try {
    sessionStorage.removeItem(PENDING_SIGN_IN_KEY);
  } catch {
    // ignore
  }
}

export function formatCountdown(seconds: number): string {
  const safe = Math.max(0, Math.ceil(seconds));
  const minutes = Math.floor(safe / 60);
  return `${minutes}:${String(safe % 60).padStart(2, "0")}`;
}
