// Fails when the backend can write a ledger event type the UI has no plain-words label for.
// It scans the backend's Java sources for the type names passed to ledger.append(...) (and the
// task service's record(...) helper), so a new event type cannot ship showing a raw code.
import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { LEDGER_LABELS, ledgerLabel } from "@/lib/trust";

const JAVA_ROOT = path.resolve(__dirname, "../../backend/src/main/java");

function javaFiles(dir: string): string[] {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const full = path.join(dir, entry.name);
    return entry.isDirectory() ? javaFiles(full) : entry.name.endsWith(".java") ? [full] : [];
  });
}

function backendLedgerTypes(): Set<string> {
  const types = new Set<string>();
  for (const file of javaFiles(JAVA_ROOT)) {
    for (const line of fs.readFileSync(file, "utf8").split(/\r?\n/)) {
      const first = line.match(/(?:ledger\.append|\brecord)\((?:[\w.()]+,\s*)*?"([A-Z][A-Z_]+)"/);
      if (first) types.add(first[1]);
      const either = line.match(/ledger\.append\(.*\?\s*"([A-Z_]+)"\s*:\s*"([A-Z_]+)"/);
      if (either) {
        types.add(either[1]);
        types.add(either[2]);
      }
    }
  }
  return types;
}

describe("ledger labels", () => {
  it("finds the backend's event types (guards against the scan silently matching nothing)", () => {
    const types = backendLedgerTypes();
    expect(types.size).toBeGreaterThan(20);
    expect(types.has("TASK_STARTED")).toBe(true);
    expect(types.has("PAYMENT_SUCCEEDED")).toBe(true);
    expect(types.has("PENDING_ADDITION_APPROVED")).toBe(true); // via record(...)
    expect(types.has("ATTEMPT_APPROVAL_REFUSED")).toBe(true); // via a ternary
  });

  it("has a label for every event type the backend can write", () => {
    const missing = [...backendLedgerTypes()].filter((type) => !LEDGER_LABELS[type]);
    expect(missing).toEqual([]);
  });

  it("falls back to readable words for an unknown type", () => {
    expect(ledgerLabel("SOMETHING_NEW_HAPPENED")).toBe("Something new happened");
  });
});
