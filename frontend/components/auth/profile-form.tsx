"use client";

import { useEffect, useState } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { Check, MapPin } from "lucide-react";
import { useAuth } from "@/components/auth/auth-provider";
import { ErrorMessage, inputClass, primaryButtonClass } from "@/components/auth/auth-ui";
import {
  AuthRequestError,
  addAddress,
  loginHref,
  safeNext,
  updateProfile,
  type AddressLabel,
} from "@/lib/auth";

const LABELS: { value: AddressLabel; text: string }[] = [
  { value: "HOME", text: "Home" },
  { value: "WORK", text: "Work" },
  { value: "OTHER", text: "Other" },
];

type Field = "name" | "email" | "line1" | "city" | "pincode";

export function ProfileForm() {
  const router = useRouter();
  const next = safeNext(useSearchParams().get("next"));
  const { status, user, setUser, refresh } = useAuth();

  const [name, setName] = useState("");
  const [email, setEmail] = useState("");
  const [line1, setLine1] = useState("");
  const [city, setCity] = useState("");
  const [pincode, setPincode] = useState("");
  const [label, setLabel] = useState<AddressLabel>("HOME");
  const [errors, setErrors] = useState<Partial<Record<Field, string>>>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [profileSaved, setProfileSaved] = useState(false);
  const [prefilled, setPrefilled] = useState(false);

  useEffect(() => {
    if (status === "guest") {
      router.replace(loginHref(`/onboarding/profile?next=${encodeURIComponent(next)}`));
    }
  }, [status, next, router]);

  // Prefill once from an existing profile (e.g. onboarding abandoned halfway).
  if (user && !prefilled) {
    setPrefilled(true);
    setName(user.name ?? "");
    setEmail(user.email ?? "");
  }

  function validate(): Partial<Record<Field, string>> {
    const found: Partial<Record<Field, string>> = {};
    if (name.trim() === "") found.name = "Enter your name.";
    else if (name.trim().length > 80) found.name = "Name must be at most 80 characters.";
    if (email.trim() !== "" && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim()))
      found.email = "Enter a valid email address.";
    if (line1.trim() === "") found.line1 = "Enter the house number and street.";
    if (city.trim() === "") found.city = "Enter the city.";
    if (!/^[1-9]\d{5}$/.test(pincode)) found.pincode = "Enter a 6-digit pincode.";
    return found;
  }

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    const found = validate();
    setErrors(found);
    setFormError(null);
    if (Object.keys(found).length > 0) {
      const first = (["name", "email", "line1", "city", "pincode"] as Field[]).find((f) => found[f]);
      if (first) document.getElementById(first)?.focus();
      return;
    }
    setSubmitting(true);
    try {
      if (!profileSaved) {
        setUser(await updateProfile(name.trim(), email.trim()));
        setProfileSaved(true);
      }
      await addAddress({ label, line1: line1.trim(), city: city.trim(), pincode });
      await refresh();
      router.replace(next);
    } catch (failure) {
      if (failure instanceof AuthRequestError && failure.status === 401) {
        router.replace(loginHref(`/onboarding/profile?next=${encodeURIComponent(next)}`));
        return;
      }
      setFormError(
        failure instanceof AuthRequestError && failure.status === 400
          ? failure.message
          : "We couldn’t save your details. Please try again.",
      );
      setSubmitting(false);
    }
  }

  if (status === "loading" || status === "guest") {
    return <div className="h-80" aria-hidden="true" />;
  }

  return (
    <form onSubmit={submit} noValidate className="flex flex-1 flex-col">
      <p className="inline-flex w-fit items-center gap-2 rounded-full bg-lime-tint px-4 py-2 text-sm font-bold text-success">
        <Check size={16} aria-hidden="true" /> Number verified
      </p>
      <h1 className="mt-6 font-heading text-[28px] font-bold leading-tight tracking-tight text-ink">
        Almost done
      </h1>
      <p className="mt-2 text-base leading-7 text-muted">
        Tell us who you are and where to deliver.
      </p>

      <TextField
        id="name"
        label="Full name"
        value={name}
        onChange={setName}
        error={errors.name}
        autoComplete="name"
        maxLength={80}
      />
      <TextField
        id="email"
        label={
          <>
            Email <span className="font-normal text-muted">(optional, for receipts)</span>
          </>
        }
        value={email}
        onChange={setEmail}
        error={errors.email}
        type="email"
        autoComplete="email"
        placeholder="you@example.com"
        maxLength={254}
      />

      <fieldset className="mt-6">
        <legend className="flex items-center gap-2 text-sm font-bold text-ink">
          <MapPin size={16} aria-hidden="true" /> Delivery address
        </legend>
        <div className="mt-2 space-y-3 rounded-2xl border border-line p-4">
          <TextField
            id="line1"
            label="House number and street"
            value={line1}
            onChange={setLine1}
            error={errors.line1}
            autoComplete="street-address"
            placeholder="12, 4th Cross, Indiranagar"
            maxLength={200}
            compact
          />
          <div className="flex gap-3">
            <div className="min-w-0 flex-[3]">
              <TextField
                id="city"
                label="City"
                value={city}
                onChange={setCity}
                error={errors.city}
                autoComplete="address-level2"
                placeholder="Bengaluru"
                maxLength={80}
                compact
              />
            </div>
            <div className="min-w-0 flex-[2]">
              <TextField
                id="pincode"
                label="Pincode"
                value={pincode}
                onChange={(value) => setPincode(value.replace(/\D/g, "").slice(0, 6))}
                error={errors.pincode}
                autoComplete="postal-code"
                inputMode="numeric"
                placeholder="560038"
                compact
              />
            </div>
          </div>
        </div>
      </fieldset>

      <fieldset className="mt-6">
        <legend className="text-sm font-bold text-ink">Save address as</legend>
        <div className="mt-3 flex gap-3">
          {LABELS.map((option) => (
            <label
              key={option.value}
              className={`flex min-h-12 min-w-20 cursor-pointer items-center justify-center rounded-full border px-5 text-base has-[:focus-visible]:outline-2 has-[:focus-visible]:outline-offset-2 has-[:focus-visible]:outline-ink ${
                label === option.value
                  ? "border-ink bg-ink font-bold text-lime"
                  : "border-line bg-white text-ink"
              }`}
            >
              <input
                type="radio"
                name="label"
                value={option.value}
                checked={label === option.value}
                onChange={() => setLabel(option.value)}
                className="sr-only"
              />
              {option.text}
            </label>
          ))}
        </div>
      </fieldset>

      {formError && <ErrorMessage>{formError}</ErrorMessage>}

      <div className="mt-auto pt-10">
        <button type="submit" disabled={submitting} className={primaryButtonClass}>
          {submitting ? "Saving…" : "Start shopping"}
        </button>
      </div>
    </form>
  );
}

function TextField({
  id,
  label,
  value,
  onChange,
  error,
  compact,
  ...input
}: {
  id: Field;
  label: React.ReactNode;
  value: string;
  onChange: (value: string) => void;
  error?: string;
  compact?: boolean;
} & Pick<
  React.InputHTMLAttributes<HTMLInputElement>,
  "type" | "autoComplete" | "placeholder" | "maxLength" | "inputMode"
>) {
  return (
    <div className={compact ? "" : "mt-6"}>
      <label htmlFor={id} className={`block text-sm ${compact ? "font-semibold text-muted" : "font-bold text-ink"}`}>
        {label}
      </label>
      <input
        id={id}
        name={id}
        value={value}
        onChange={(event) => onChange(event.target.value)}
        aria-invalid={error ? true : undefined}
        aria-describedby={error ? `${id}-error` : undefined}
        className={`${inputClass} mt-2`}
        {...input}
      />
      {error && <ErrorMessage id={`${id}-error`}>{error}</ErrorMessage>}
    </div>
  );
}
