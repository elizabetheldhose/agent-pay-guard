// Fails when the backend's ledger event types and the UI's plain-words labels drift apart.
//
// It scans the backend's Java sources for every call that writes a ledger entry and reads the event type from the
// call. Writes go through three helpers that take the type as a variable (AssistantLedger.append, TaskService.record,
// PaymentLedger.append); every caller of those, and every direct LedgerService.append, must pass a string literal so
// this scan sees it. A write that passes a non-literal type anywhere else fails here, so a new write path cannot
// slip past the scan. Then the set of types found must EQUAL the keys of LEDGER_LABELS: a missing label would show
// a raw code in the UI, and an unused label means a type was removed or renamed.
import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { LEDGER_LABELS, ledgerLabel } from "@/lib/trust";

const JAVA_ROOT = path.resolve(__dirname, "../../backend/src/main/java");

/** The only places allowed to pass a variable named `type` to the ledger: the three helpers. */
const HELPER_FILES = new Set(["AssistantLedger.java", "TaskService.java", "PaymentLedger.java"]);

function javaFiles(dir: string): string[] {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const full = path.join(dir, entry.name);
    return entry.isDirectory() ? javaFiles(full) : entry.name.endsWith(".java") ? [full] : [];
  });
}

interface Scan {
  types: Set<string>;
  nonLiteral: string[];
}

function scanBackend(): Scan {
  const types = new Set<string>();
  const nonLiteral: string[] = [];
  for (const file of javaFiles(JAVA_ROOT)) {
    const source = fs.readFileSync(file, "utf8");
    // Fields that hold a ledger writer; calls are only recognised on those names.
    const receivers = [...source.matchAll(/\b(?:LedgerService|AssistantLedger|PaymentLedger)\s+(\w+)\s*[;,)=]/g)].map(
      (m) => m[1],
    );
    if (receivers.length === 0) continue;
    const name = path.basename(file);
    const calls = [
      ...[...new Set(receivers)].flatMap((r) => [...source.matchAll(new RegExp(`\\b${r}\\.append\\(([^;]*);`, "g"))]),
      // TaskService's own record(...) helper: an unqualified call (not someone else's .record(...)) and not its declaration.
      ...[...source.matchAll(/(?<![\w.])(?<!void\s)record\(([^;]*);/g)],
    ];
    for (const call of calls) {
      const args = call[1];
      const literal =
        args.match(/^\s*"([A-Z][A-Z_]+)"/) ?? // PaymentLedger.append("TYPE", ...)
        args.match(/^\s*[\w.()]+,\s*"([A-Z][A-Z_]+)"/) ?? // append(userId, "TYPE", ...)
        args.match(/^\s*\w+,\s*\w+,\s*"([A-Z][A-Z_]+)"/); // TaskService.record(userId, taskId, "TYPE", ...)
      if (literal) {
        types.add(literal[1]);
        continue;
      }
      const either = args.match(/^\s*[\w.()]+,\s*[^"?,]*\?\s*"([A-Z][A-Z_]+)"\s*:\s*"([A-Z][A-Z_]+)"/);
      if (either) {
        types.add(either[1]);
        types.add(either[2]);
        continue;
      }
      const passesTypeVariable = /^\s*[\w.()]+,\s*type\s*,/.test(args);
      if (!(passesTypeVariable && HELPER_FILES.has(name))) {
        nonLiteral.push(`${name}: ${call[0].split("\n")[0].trim()}`);
      }
    }
  }
  return { types, nonLiteral };
}

describe("ledger labels", () => {
  const scan = scanBackend();

  it("every ledger write passes a literal type, except inside the three known helpers", () => {
    expect(scan.nonLiteral).toEqual([]);
  });

  it("has a label for every event type the backend writes, and no label for a type it never writes", () => {
    const labelled = Object.keys(LEDGER_LABELS);
    const missingLabels = [...scan.types].filter((type) => !labelled.includes(type)).sort();
    const unusedLabels = labelled.filter((type) => !scan.types.has(type)).sort();
    expect({ missingLabels, unusedLabels }).toEqual({ missingLabels: [], unusedLabels: [] });
  });

  it("falls back to readable words for an unknown type", () => {
    expect(ledgerLabel("SOMETHING_NEW_HAPPENED")).toBe("Something new happened");
  });
});
