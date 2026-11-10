"use client";

import { useRef } from "react";

const LENGTH = 6;

interface OtpInputProps {
  value: string;
  onChange: (value: string) => void;
  /** Called once all six digits are present. */
  onComplete?: (value: string) => void;
  disabled?: boolean;
  invalid?: boolean;
  describedBy?: string;
}

/**
 * Six single-digit boxes that behave like one field: typing advances, Backspace goes back,
 * arrow keys move, and pasting (or SMS autofill via autocomplete="one-time-code") fills all
 * boxes at once.
 */
export function OtpInput({
  value,
  onChange,
  onComplete,
  disabled,
  invalid,
  describedBy,
}: OtpInputProps) {
  const refs = useRef<Array<HTMLInputElement | null>>([]);
  const digits = Array.from({ length: LENGTH }, (_, i) => value[i] ?? "");

  function focus(index: number) {
    refs.current[Math.max(0, Math.min(LENGTH - 1, index))]?.focus();
  }

  function commit(next: string, focusIndex: number) {
    const clean = next.replace(/\D/g, "").slice(0, LENGTH);
    onChange(clean);
    focus(focusIndex);
    if (clean.length === LENGTH) onComplete?.(clean);
  }

  function handleInput(index: number, raw: string) {
    let typed = raw.replace(/\D/g, "");
    if (typed.length === 0) return;
    // The first box allows 6 characters (for autofill), so typing next to its existing digit
    // yields two; keep just the new one rather than treating it as a paste.
    const existing = digits[index];
    if (typed.length === 2 && existing) {
      if (typed[0] === existing) typed = typed[1];
      else if (typed[1] === existing) typed = typed[0];
    }
    if (typed.length > 1) {
      // Autofill or paste into one box: spread from the start.
      commit(typed, Math.min(typed.length, LENGTH - 1));
      return;
    }
    const chars = digits.slice();
    chars[index] = typed;
    const next = chars.join("").slice(0, LENGTH);
    commit(next, index + 1);
  }

  function handleKeyDown(index: number, event: React.KeyboardEvent<HTMLInputElement>) {
    if (event.key === "Backspace") {
      event.preventDefault();
      const chars = digits.slice();
      if (chars[index]) {
        chars[index] = "";
        onChange(chars.join(""));
        focus(index);
      } else if (index > 0) {
        chars[index - 1] = "";
        onChange(chars.slice(0, index - 1).join(""));
        focus(index - 1);
      }
    } else if (event.key === "ArrowLeft") {
      event.preventDefault();
      focus(index - 1);
    } else if (event.key === "ArrowRight") {
      event.preventDefault();
      focus(index + 1);
    }
  }

  function handlePaste(event: React.ClipboardEvent<HTMLInputElement>) {
    const pasted = event.clipboardData.getData("text").replace(/\D/g, "");
    if (pasted.length === 0) return;
    event.preventDefault();
    commit(pasted, Math.min(pasted.length, LENGTH - 1));
  }

  return (
    <div
      role="group"
      aria-label="6-digit code"
      aria-describedby={describedBy}
      className="flex justify-between gap-2"
    >
      {digits.map((digit, index) => {
        const active = !disabled && index === Math.min(value.length, LENGTH - 1);
        return (
          <input
            key={index}
            ref={(element) => {
              refs.current[index] = element;
            }}
            type="text"
            inputMode="numeric"
            pattern="[0-9]*"
            // Only the first box takes the SMS autofill; it then spreads the code.
            autoComplete={index === 0 ? "one-time-code" : "off"}
            maxLength={index === 0 ? LENGTH : 1}
            aria-label={`Digit ${index + 1} of ${LENGTH}`}
            aria-invalid={invalid || undefined}
            disabled={disabled}
            value={digit}
            onChange={(event) => handleInput(index, event.target.value)}
            onKeyDown={(event) => handleKeyDown(index, event)}
            onPaste={handlePaste}
            onFocus={(event) => event.target.select()}
            className={`h-14 min-w-0 flex-1 rounded-2xl border text-center font-heading text-2xl font-bold text-ink focus:outline-none sm:h-16 ${
              invalid
                ? "border-red-700"
                : digit
                  ? "border-ink"
                  : active
                    ? "border-2 border-ink bg-lime-tint"
                    : "border-line"
            } focus:border-2 focus:border-ink focus:bg-lime-tint disabled:bg-ground disabled:text-muted`}
          />
        );
      })}
    </div>
  );
}
