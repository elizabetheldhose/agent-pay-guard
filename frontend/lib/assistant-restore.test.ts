// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { recoverActiveTask, restoreTask } from "./assistant-restore";
import { rememberTask, rememberedTask, type AssistantStatus } from "./assistant";

const ACTIVE = "42adb5e7-834b-46d5-b8e6-872356996cca";
const OTHER = "11111111-2222-3333-4444-555555555555";

function task(id: string) {
  return {
    id,
    message: "Restock my basics",
    state: "AWAITING_USER",
    scope: null,
    summary: null,
    failReason: null,
    attemptId: null,
    pendingAdditions: [],
  };
}

const status = (activeTaskId: string | null): AssistantStatus => ({
  enabled: true,
  agentId: "agent",
  mandate: { id: "m", remainingThisWeekPaise: 100_000 },
  activeTaskId,
});

type Answer = { status: number; body?: unknown } | "network";
let answers: Record<string, Answer>;
let asked: string[];

beforeEach(() => {
  answers = {};
  asked = [];
  window.sessionStorage.clear();
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string) => {
      asked.push(url);
      const answer = answers[url] ?? { status: 404, body: { detail: "No such thing" } };
      if (answer === "network") throw new TypeError("Failed to fetch");
      return new Response(JSON.stringify(answer.body ?? {}), {
        status: answer.status,
        headers: { "Content-Type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  vi.unstubAllGlobals();
});

const taskUrl = (id: string) => `/api/assistant/tasks/${id}`;

describe("restoreTask", () => {
  it("shows the remembered task", async () => {
    rememberTask(ACTIVE);
    answers[taskUrl(ACTIVE)] = { status: 200, body: task(ACTIVE) };
    const restored = await restoreTask(status(ACTIVE));
    expect(restored).toMatchObject({ kind: "task", task: { id: ACTIVE } });
    expect(asked).toEqual([taskUrl(ACTIVE)]);
  });

  it("finds the server's active task when this tab remembers nothing", async () => {
    answers[taskUrl(ACTIVE)] = { status: 200, body: task(ACTIVE) };
    const restored = await restoreTask(status(ACTIVE));
    expect(restored).toMatchObject({ kind: "task", task: { id: ACTIVE } });
    expect(rememberedTask()).toBe(ACTIVE);
  });

  it("forgets a remembered task the server says is gone (404) and uses the active one", async () => {
    rememberTask(OTHER);
    answers[taskUrl(OTHER)] = { status: 404 };
    answers[taskUrl(ACTIVE)] = { status: 200, body: task(ACTIVE) };
    const restored = await restoreTask(status(ACTIVE));
    expect(restored).toMatchObject({ kind: "task", task: { id: ACTIVE } });
    expect(rememberedTask()).toBe(ACTIVE);
  });

  it("forgets a remembered task that is not this user's (403)", async () => {
    rememberTask(OTHER);
    answers[taskUrl(OTHER)] = { status: 403 };
    expect(await restoreTask(status(null))).toEqual({ kind: "none" });
    expect(rememberedTask()).toBeNull();
  });

  it("keeps a remembered task on a server error and asks for a retry", async () => {
    rememberTask(ACTIVE);
    answers[taskUrl(ACTIVE)] = { status: 503, body: { detail: "down" } };
    expect(await restoreTask(status(ACTIVE))).toEqual({ kind: "retry" });
    expect(rememberedTask()).toBe(ACTIVE);
    expect(asked).toEqual([taskUrl(ACTIVE)]);
  });

  it("keeps a remembered task on a network error and asks for a retry", async () => {
    rememberTask(ACTIVE);
    answers[taskUrl(ACTIVE)] = "network";
    expect(await restoreTask(null)).toEqual({ kind: "retry" });
    expect(rememberedTask()).toBe(ACTIVE);
  });

  it("asks for a retry, not an empty chat, when the active task cannot be read", async () => {
    answers[taskUrl(ACTIVE)] = { status: 500 };
    expect(await restoreTask(status(ACTIVE))).toEqual({ kind: "retry" });
  });

  it("has nothing to show when nothing is remembered or active", async () => {
    expect(await restoreTask(status(null))).toEqual({ kind: "none" });
    expect(asked).toEqual([]);
  });
});

describe("recoverActiveTask", () => {
  it("attaches the active task once", async () => {
    answers["/api/assistant/status"] = { status: 200, body: status(ACTIVE) };
    answers[taskUrl(ACTIVE)] = { status: 200, body: task(ACTIVE) };
    expect(await recoverActiveTask()).toMatchObject({ id: ACTIVE });
    expect(rememberedTask()).toBe(ACTIVE);
    expect(asked).toEqual(["/api/assistant/status", taskUrl(ACTIVE)]);
  });

  it("does not loop when the status names a task that cannot be read", async () => {
    answers["/api/assistant/status"] = { status: 200, body: status(ACTIVE) };
    answers[taskUrl(ACTIVE)] = { status: 500 };
    expect(await recoverActiveTask()).toBeNull();
    expect(asked).toEqual(["/api/assistant/status", taskUrl(ACTIVE)]);
    expect(rememberedTask()).toBeNull();
  });

  it("gives up when there is no active task", async () => {
    answers["/api/assistant/status"] = { status: 200, body: status(null) };
    expect(await recoverActiveTask()).toBeNull();
    expect(asked).toEqual(["/api/assistant/status"]);
  });

  it("gives up when the status cannot be read", async () => {
    answers["/api/assistant/status"] = "network";
    expect(await recoverActiveTask()).toBeNull();
    expect(asked).toEqual(["/api/assistant/status"]);
  });
});
