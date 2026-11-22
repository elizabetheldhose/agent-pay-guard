// @vitest-environment jsdom
import { cleanup, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AssistantView } from "@/components/assistant/assistant-view";
import { rememberTask, rememberedTask } from "@/lib/assistant";

const ACTIVE = "42adb5e7-834b-46d5-b8e6-872356996cca";

function activeTask(id = ACTIVE) {
  return {
    id,
    message: "Restock my basics: bananas, tomatoes and milk.",
    state: "AWAITING_USER",
    scope: null,
    summary: null,
    failReason: null,
    attemptId: null,
    pendingAdditions: [],
  };
}

function status(activeTaskId: string | null) {
  return {
    enabled: true,
    agentId: "agent",
    mandate: { id: "m", remainingThisWeekPaise: 100_000 },
    devDemo: false,
    activeTaskId,
  };
}

interface Reply {
  status: number;
  body?: unknown;
}

let replies: Map<string, Reply[]>;
let asked: string[];

/** The next reply for "METHOD /path"; the last one repeats. Anything unplanned is a 404. */
function reply(key: string, ...list: Reply[]) {
  replies.set(key, list);
}

class FakeEventSource {
  addEventListener() {}
  close() {}
}

beforeEach(() => {
  replies = new Map();
  asked = [];
  window.sessionStorage.clear();
  vi.stubGlobal("EventSource", FakeEventSource);
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const key = `${init?.method ?? "GET"} ${url}`;
      asked.push(key);
      const list = replies.get(key) ?? [{ status: 404, body: { detail: "Not found" } }];
      const next = list.length > 1 ? list.shift()! : list[0];
      return new Response(JSON.stringify(next.body ?? {}), {
        status: next.status,
        headers: { "Content-Type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("AssistantView: finding an unfinished task", () => {
  it("shows the server's active task, with its cancel button, when this tab remembers nothing", async () => {
    reply("GET /api/assistant/status", { status: 200, body: status(ACTIVE) });
    reply(`GET /api/assistant/tasks/${ACTIVE}`, { status: 200, body: activeTask() });
    render(<AssistantView />);

    expect(await screen.findByRole("button", { name: "Cancel task" })).toBeTruthy();
    expect(screen.getByText("Restock my basics: bananas, tomatoes and milk.")).toBeTruthy();
    expect(screen.queryByText("What should I get?")).toBeNull();
    expect(rememberedTask()).toBe(ACTIVE);
  });

  it("starts empty when there is no unfinished task", async () => {
    reply("GET /api/assistant/status", { status: 200, body: status(null) });
    render(<AssistantView />);
    expect(await screen.findByText("What should I get?")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Cancel task" })).toBeNull();
  });

  it("forgets a remembered task that is gone (404) and falls back to the empty start", async () => {
    rememberTask("gone-task");
    reply("GET /api/assistant/status", { status: 200, body: status(null) });
    render(<AssistantView />);
    expect(await screen.findByText("What should I get?")).toBeTruthy();
    expect(rememberedTask()).toBeNull();
  });

  it("shows a retry, not an empty chat, when the task cannot be read, and keeps the remembered id", async () => {
    rememberTask(ACTIVE);
    reply("GET /api/assistant/status", { status: 200, body: status(ACTIVE) });
    reply(`GET /api/assistant/tasks/${ACTIVE}`, { status: 503, body: { detail: "down" } }, { status: 200, body: activeTask() });
    render(<AssistantView />);

    const retry = await screen.findByRole("button", { name: "Try again" });
    expect(screen.getByRole("alert").textContent).toContain("couldn’t load your current request");
    expect(screen.queryByText("What should I get?")).toBeNull();
    expect(rememberedTask()).toBe(ACTIVE);

    await userEvent.click(retry);
    expect(await screen.findByRole("button", { name: "Cancel task" })).toBeTruthy();
  });
});

describe("AssistantView: a new request while one is already in progress (409)", () => {
  async function submit(text: string) {
    await userEvent.type(await screen.findByPlaceholderText(/./), text);
    await userEvent.click(screen.getByRole("button", { name: /send/i }));
  }

  const inProgress = {
    status: 409,
    body: { detail: "You already have a request in progress. Finish or cancel it first.", code: "task_in_progress" },
  };

  it("attaches the active task once instead of only showing the error", async () => {
    // The page opened without knowing the task: the first status says none, the later one names it.
    reply(
      "GET /api/assistant/status",
      { status: 200, body: status(null) },
      { status: 200, body: status(ACTIVE) },
    );
    reply("POST /api/assistant/tasks", inProgress);
    reply(`GET /api/assistant/tasks/${ACTIVE}`, { status: 200, body: activeTask() });
    render(<AssistantView />);

    await submit("Get me some tomatoes");

    expect(await screen.findByRole("button", { name: "Cancel task" })).toBeTruthy();
    expect(screen.queryByText(/already have a request in progress/)).toBeNull();
    expect(asked.filter((k) => k === "POST /api/assistant/tasks")).toHaveLength(1);
    expect(asked.filter((k) => k === `GET /api/assistant/tasks/${ACTIVE}`)).toHaveLength(1);
  });

  it("shows the error and does not loop when the active task cannot be read", async () => {
    reply("GET /api/assistant/status", { status: 200, body: status(ACTIVE) });
    reply("POST /api/assistant/tasks", inProgress);
    reply(`GET /api/assistant/tasks/${ACTIVE}`, { status: 500 });
    render(<AssistantView />);

    // The page's own load of the same task failed too, so it is offering a retry; start a request anyway.
    await screen.findByRole("button", { name: "Try again" });
    const taskGets = () => asked.filter((k) => k === `GET /api/assistant/tasks/${ACTIVE}`).length;
    const statusGets = () => asked.filter((k) => k === "GET /api/assistant/status").length;
    const [tasksBefore, statusBefore] = [taskGets(), statusGets()];
    await submit("Get me some tomatoes");

    // The original error stays on screen...
    expect(await screen.findByText(/already have a request in progress/)).toBeTruthy();
    // ...after exactly one recovery attempt (one status read, one task read) and no repeat.
    expect(asked.filter((k) => k === "POST /api/assistant/tasks")).toHaveLength(1);
    expect(taskGets() - tasksBefore).toBe(1);
    expect(statusGets() - statusBefore).toBe(1);
    expect(screen.queryByRole("button", { name: "Cancel task" })).toBeNull();
  });
});
