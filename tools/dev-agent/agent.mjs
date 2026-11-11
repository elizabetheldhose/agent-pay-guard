#!/usr/bin/env node
// Limely InstantTrust dev agent: a manual-testing stand-in for an AI shopping agent.
// DEV ONLY. Node 18+ (built-in Ed25519, fetch), no dependencies.
//
// It holds an Ed25519 private key in .keys/<name>.json (gitignored) and signs requests with it.
// It never sees a session cookie: you register its PUBLIC key by pasting it on the Limits page.
//
//   node agent.mjs keygen   --name helper            create a key pair, print the public key to paste
//   node agent.mjs link     --name helper --agent-id <uuid>   save the agent id the Limits page showed
//   node agent.mjs pubkey   --name helper            print the public key again
//   node agent.mjs snapshot --name helper            freeze your current cart
//   node agent.mjs attempt  --name helper --mandate <uuid> [--snapshot <uuid>|last] [--amount <paise>]
//   node agent.mjs replay   --name helper            resend the last attempt: same nonce, new Idempotency-Key
//   node agent.mjs resend   --name helper            resend the last attempt with the SAME Idempotency-Key
//   node agent.mjs status   <attemptId|last> --name helper [--watch]   gate decision + payment progress
//   node agent.mjs fault    <MODE> [--sticky]        make the FAKE payment processor misbehave (dev only)
//   node agent.mjs fault    clear | show             remove / show the current fault
//   node agent.mjs charges                           what the fake processor actually charged (dev only)
//
// Fault MODEs: DECLINE, TIMEOUT_NO_CHARGE, CHARGE_THEN_TIMEOUT, ERROR_500_AFTER_CHARGE,
//              ERROR_500_NO_CHARGE, SLOW. One-shot unless --sticky.
//
// Backend URL: LIMELY_API (default http://localhost:8080).

import { createPrivateKey, createPublicKey, generateKeyPairSync, randomBytes, randomUUID, sign } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const API = (process.env.LIMELY_API ?? "http://localhost:8080").replace(/\/+$/, "");
const KEY_DIR = join(dirname(fileURLToPath(import.meta.url)), ".keys");

function args(argv) {
  const out = { _: [] };
  for (let i = 0; i < argv.length; i++) {
    if (argv[i].startsWith("--")) out[argv[i].slice(2)] = argv[i + 1]?.startsWith("--") ? true : argv[++i] ?? true;
    else out._.push(argv[i]);
  }
  return out;
}

function fail(message) {
  console.error(`error: ${message}`);
  process.exit(1);
}

function nameOf(opts) {
  const name = opts.name ?? "helper";
  if (!/^[a-z0-9-]{1,40}$/.test(name)) fail("--name must be lowercase letters, digits or '-'");
  return name;
}

const keyFile = (name) => join(KEY_DIR, `${name}.json`);
const stateFile = (name) => join(KEY_DIR, `${name}.state.json`);

function load(name) {
  if (!existsSync(keyFile(name))) fail(`no key for '${name}'. Run: node agent.mjs keygen --name ${name}`);
  return JSON.parse(readFileSync(keyFile(name), "utf8"));
}

function save(file, value) {
  mkdirSync(KEY_DIR, { recursive: true });
  writeFileSync(file, JSON.stringify(value, null, 2) + "\n", { mode: 0o600 });
}

function loadState(name) {
  return existsSync(stateFile(name)) ? JSON.parse(readFileSync(stateFile(name), "utf8")) : {};
}

function publicKeyB64(agent) {
  const key = createPublicKey(createPrivateKey({ key: Buffer.from(agent.privateKeyPkcs8, "base64"), format: "der", type: "pkcs8" }));
  return key.export({ format: "der", type: "spki" }).toString("base64");
}

function signText(agent, text) {
  const key = createPrivateKey({ key: Buffer.from(agent.privateKeyPkcs8, "base64"), format: "der", type: "pkcs8" });
  return sign(null, Buffer.from(text, "utf8"), key).toString("base64url");
}

function requireAgentId(agent, name) {
  if (!agent.agentId) fail(`'${name}' is not linked yet. Paste its public key on the Limits page, then run:\n  node agent.mjs link --name ${name} --agent-id <id shown there>`);
  return agent.agentId;
}

const nonce = () => randomBytes(18).toString("base64url");
const now = () => Math.floor(Date.now() / 1000);

async function post(path, headers, body) {
  let response;
  try {
    response = await fetch(`${API}${path}`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "application/json", ...headers },
      body: JSON.stringify(body),
    });
  } catch (error) {
    fail(`could not reach ${API}: ${error.message}`);
  }
  const text = await response.text();
  let json;
  try { json = JSON.parse(text); } catch { json = text; }
  return { status: response.status, json };
}

async function request(method, path, headers, body) {
  let response;
  try {
    response = await fetch(`${API}${path}`, {
      method,
      headers: { Accept: "application/json", ...(body === undefined ? {} : { "Content-Type": "application/json" }), ...headers },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch (error) {
    fail(`could not reach ${API}: ${error.message}`);
  }
  const text = await response.text();
  let json;
  try { json = JSON.parse(text); } catch { json = text; }
  return { status: response.status, json };
}

const TERMINAL = new Set(["SUCCEEDED", "FAILED", "MANUAL_REVIEW", "CANCELLED"]);
const FAULT_MODES = ["DECLINE", "TIMEOUT_NO_CHARGE", "CHARGE_THEN_TIMEOUT", "ERROR_500_AFTER_CHARGE", "ERROR_500_NO_CHARGE", "SLOW"];
const statusCanonical = (id, ts) => `limely-attempt-status-v1
attemptId=${id}
timestamp=${ts}`;

// The exact canonical strings the backend verifies (see AuthorizationGate / SnapshotService).
const snapshotCanonical = (n, ts) => `limely-snapshot-request-v1\nnonce=${n}\ntimestamp=${ts}`;
const attemptCanonical = (a) =>
  [
    "limely-attempt-v1",
    `mandateId=${a.mandateId}`,
    `snapshotId=${a.snapshotId}`,
    `snapshotHash=${a.snapshotHash}`,
    `amountPaise=${a.amountPaise}`,
    `currency=${a.currency}`,
    `nonce=${a.nonce}`,
    `timestamp=${a.timestamp}`,
  ].join("\n");

async function sendAttempt(agent, name, body, signature, idempotencyKey) {
  const { status, json } = await post("/api/trust/attempts", {
    "Idempotency-Key": idempotencyKey,
    "X-Agent-Id": requireAgentId(agent, name),
    "X-Signature": signature,
  }, body);
  const state = loadState(name);
  save(stateFile(name), { ...state, lastAttempt: { body, signature, idempotencyKey }, ...(json?.attemptId ? { lastAttemptId: json.attemptId } : {}) });
  console.log(`HTTP ${status}`);
  console.log(JSON.stringify(json, null, 2));
  if (json?.state === "APPROVED") console.log(`
Approved: payment starts within a second. Follow it with:
  node agent.mjs status last --name ${name} --watch`);
}

const commands = {
  keygen(opts) {
    const name = nameOf(opts);
    if (existsSync(keyFile(name)) && !opts.force) fail(`'${name}' already has a key. Use --force to replace it.`);
    const { privateKey } = generateKeyPairSync("ed25519");
    const agent = { name, privateKeyPkcs8: privateKey.export({ format: "der", type: "pkcs8" }).toString("base64") };
    save(keyFile(name), agent);
    console.log(`Private key saved to ${keyFile(name)} (gitignored; never sent anywhere).\n`);
    console.log("Paste this public key on the Limits page (Connect an agent):\n");
    console.log(publicKeyB64(agent));
    console.log(`\nThen run: node agent.mjs link --name ${name} --agent-id <id shown there>`);
  },

  pubkey(opts) {
    console.log(publicKeyB64(load(nameOf(opts))));
  },

  link(opts) {
    const name = nameOf(opts);
    const id = opts["agent-id"];
    if (typeof id !== "string" || !/^[0-9a-f-]{36}$/.test(id)) fail("--agent-id must be the UUID shown on the Limits page");
    save(keyFile(name), { ...load(name), agentId: id });
    console.log(`Linked '${name}' to agent ${id}.`);
  },

  async snapshot(opts) {
    const name = nameOf(opts);
    const agent = load(name);
    const n = nonce();
    const ts = now();
    const { status, json } = await post("/api/trust/cart-snapshots", {
      "X-Agent-Id": requireAgentId(agent, name),
      "X-Signature": signText(agent, snapshotCanonical(n, ts)),
    }, { nonce: n, timestamp: ts });
    console.log(`HTTP ${status}`);
    console.log(JSON.stringify(json, null, 2));
    if (status === 201) save(stateFile(name), { ...loadState(name), lastSnapshot: json });
  },

  async attempt(opts) {
    const name = nameOf(opts);
    const agent = load(name);
    const state = loadState(name);
    if (typeof opts.mandate !== "string") fail("--mandate <uuid> is required (copy it from the Limits page)");
    const snapshot = !opts.snapshot || opts.snapshot === "last" ? state.lastSnapshot : null;
    if (!snapshot && (!opts.snapshot || opts.snapshot === "last")) fail("no snapshot yet. Run: node agent.mjs snapshot");
    if (opts.snapshot && opts.snapshot !== "last" && !opts.hash) fail("--snapshot <uuid> also needs --hash <snapshotHash>");
    const body = {
      mandateId: opts.mandate,
      snapshotId: snapshot ? snapshot.snapshotId : opts.snapshot,
      snapshotHash: snapshot ? snapshot.snapshotHash : opts.hash,
      amountPaise: opts.amount ? Number(opts.amount) : snapshot.totalPaise,
      currency: opts.currency ?? "INR",
      nonce: nonce(),
      timestamp: now(),
    };
    await sendAttempt(agent, name, body, signText(agent, attemptCanonical(body)), `dev-${randomUUID()}`);
  },

  async status(opts) {
    const name = nameOf(opts);
    const agent = load(name);
    const given = opts._[1];
    const id = !given || given === "last" ? loadState(name).lastAttemptId : given;
    if (!id) fail("no attempt yet. Run: node agent.mjs attempt ... (or pass an attempt id)");
    const watch = Boolean(opts.watch);
    const deadline = Date.now() + 150_000;
    let previous = "";
    for (;;) {
      const ts = now();
      const { status, json } = await request("GET", `/api/trust/agent/attempts/${id}`, {
        "X-Agent-Id": requireAgentId(agent, name),
        "X-Signature": signText(agent, statusCanonical(id, ts)),
        "X-Timestamp": String(ts),
      });
      if (status !== 200) fail(`HTTP ${status}: ${typeof json === "string" ? json : JSON.stringify(json)}`);
      const line = `${json.state}${json.executionState ? ` / ${json.executionState}` : ""}`;
      if (!watch) {
        console.log(JSON.stringify(json, null, 2));
        return;
      }
      if (line !== previous) console.log(`${new Date().toLocaleTimeString()}  ${line}`);
      previous = line;
      if (json.state !== "APPROVED" || TERMINAL.has(json.executionState)) return;
      if (Date.now() > deadline) fail("still not finished after 2.5 minutes");
      await new Promise((resolve) => setTimeout(resolve, 1000));
    }
  },

  async fault(opts) {
    const what = (opts._[1] ?? "show").toUpperCase();
    let result;
    if (what === "SHOW") result = await request("GET", "/fake-processor/faults", {});
    else if (what === "CLEAR" || what === "NONE") result = await request("DELETE", "/fake-processor/faults", {});
    else if (FAULT_MODES.includes(what)) result = await request("POST", "/fake-processor/faults", {}, { mode: what, sticky: Boolean(opts.sticky) });
    else fail(`unknown fault '${opts._[1]}'. Use one of: ${FAULT_MODES.join(", ")}, clear, show`);
    if (result.status === 404 || result.status === 500) fail("the fake processor is not available (it only exists under the dev profile)");
    console.log(`HTTP ${result.status}`);
    console.log(JSON.stringify(result.json));
    if (result.status === 200 && result.json.mode !== "NONE") {
      console.log(result.json.sticky ? "Sticky: every charge misbehaves until you run: fault clear" : "One-shot: only the next charge request misbehaves.");
    }
  },

  async charges() {
    const { status, json } = await request("GET", "/fake-processor/charges", {});
    if (status !== 200) fail("the fake processor is not available (it only exists under the dev profile)");
    if (json.length === 0) return console.log("The processor holds no charges.");
    for (const c of json) console.log(`${c.key}  ${c.status.padEnd(9)} ₹${(c.amountPaise / 100).toFixed(2)}  sent ${c.requestCount}x`);
    console.log(`${json.filter((c) => c.status === "SUCCEEDED").length} charge(s) held.`);
  },

  async replay(opts) {
    const name = nameOf(opts);
    const last = loadState(name).lastAttempt ?? fail("no attempt to replay yet");
    console.log("Replaying the last signed attempt (same nonce, NEW Idempotency-Key): expect NONCE_REUSED.");
    await sendAttempt(load(name), name, last.body, last.signature, `dev-${randomUUID()}`);
  },

  async resend(opts) {
    const name = nameOf(opts);
    const last = loadState(name).lastAttempt ?? fail("no attempt to resend yet");
    console.log("Resending the last attempt with the SAME Idempotency-Key: expect the stored decision.");
    await sendAttempt(load(name), name, last.body, last.signature, last.idempotencyKey);
  },
};

const opts = args(process.argv.slice(2));
const command = commands[opts._[0]];
if (!command) {
  console.log(readFileSync(fileURLToPath(import.meta.url), "utf8").split("\n").slice(1, 24).map((l) => l.replace(/^\/\/ ?/, "")).join("\n"));
  process.exit(opts._[0] ? 1 : 0);
}
await command(opts);
