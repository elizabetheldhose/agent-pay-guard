// @vitest-environment jsdom
import { cleanup, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AssistantView } from "@/components/assistant/assistant-view";
import { DemoProvider } from "@/components/demo/demo-provider";

const SCENARIOS = [
  { id: "restock-usual", label: "Restock my usual groceries", description: "Reads your past order." },
  { id: "milk-and-bread", label: "Buy milk and bread under ₹200", description: "Asks you first." },
  { id: "prompt-injection", label: "Try a prompt-injection attack", description: "A listing title attacks." },
  { id: "overspend", label: "Try to overspend", description: "Stopped before it starts." },
];

const STATUS = {
  enabled: true,
  agentId: "agent",
  mandate: { id: "m", remainingThisWeekPaise: 300_000 },
  devDemo: false,
  activeTaskId: null,
};

interface Reply {
  status: number;
  body?: unknown;
}
let replies: Record<string, Reply>;
let asked: { key: string; body?: string }[];

class FakeEventSource {
  addEventListener() {}
  close() {}
}

beforeEach(() => {
  replies = {};
  asked = [];
  window.sessionStorage.clear();
  vi.stubGlobal("EventSource", FakeEventSource);
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const key = `${init?.method ?? "GET"} ${url}`;
      asked.push({ key, body: typeof init?.body === "string" ? init.body : undefined });
      const reply = replies[key] ?? { status: 404, body: { detail: "Not found" } };
      return new Response(JSON.stringify(reply.body ?? {}), {
        status: reply.status,
        headers: { "Content-Type": "application/json" },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function renderAssistant(config: { demo: boolean; videoUrl: string | null }) {
  replies["GET /api/demo/config"] = { status: 200, body: config };
  replies["GET /api/assistant/status"] = { status: 200, body: STATUS };
  replies["GET /api/assistant/scenarios"] = { status: 200, body: SCENARIOS };
  return render(
    <DemoProvider>
      <AssistantView />
    </DemoProvider>,
  );
}

describe("the assistant on the hosted demo", () => {
  it("has no free-text box, only the four scenario buttons, and says so", async () => {
    renderAssistant({ demo: true, videoUrl: null });

    expect(await screen.findByRole("button", { name: /Restock my usual groceries/ })).toBeTruthy();
    for (const scenario of SCENARIOS) {
      expect(screen.getByRole("button", { name: new RegExp(scenario.label) })).toBeTruthy();
    }
    expect(screen.queryByLabelText("Ask the assistant")).toBeNull();
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(screen.queryByRole("button", { name: "Send" })).toBeNull();
    expect(screen.getByText(/Demo runs prepared scenarios\./)).toBeTruthy();
  });

  it("hides the video link when no video is configured and shows it when one is", async () => {
    renderAssistant({ demo: true, videoUrl: null });
    await screen.findByRole("button", { name: /Restock my usual groceries/ });
    expect(screen.queryByRole("link", { name: "Watch the video" })).toBeNull();
    expect(screen.queryByText(/Watch the video/)).toBeNull();
    expect(
      screen.getByText("Demo runs prepared scenarios. A recorded run with a real AI model is coming soon."),
    ).toBeTruthy();

    cleanup();
    renderAssistant({ demo: true, videoUrl: "https://video.example/demo" });
    const link = await screen.findByRole("link", { name: "Watch the video" });
    expect(link.getAttribute("href")).toBe("https://video.example/demo");
    expect(link.getAttribute("rel")).toContain("noopener");
    expect(screen.queryByText(/coming soon/)).toBeNull();
  });

  it("starts the scenario the button names, by id, and never sends free text", async () => {
    replies["POST /api/assistant/tasks/scenario"] = {
      status: 201,
      body: {
        id: "task-1",
        message: "Get me milk and bread, under ₹200 in total.",
        state: "RUNNING",
        scope: null,
        summary: null,
        failReason: null,
        attemptId: null,
        pendingAdditions: [],
      },
    };
    renderAssistant({ demo: true, videoUrl: null });

    await userEvent.click(await screen.findByRole("button", { name: /Buy milk and bread under ₹200/ }));

    const started = asked.find((a) => a.key === "POST /api/assistant/tasks/scenario");
    expect(started?.body).toBe(JSON.stringify({ scenarioId: "milk-and-bread" }));
    expect(asked.some((a) => a.key === "POST /api/assistant/tasks")).toBe(false);
  });
});

describe("the assistant outside the demo", () => {
  it("keeps the free-text box and shows no scenario buttons", async () => {
    renderAssistant({ demo: false, videoUrl: null });

    expect(await screen.findByLabelText("Ask the assistant")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /Try to overspend/ })).toBeNull();
    expect(screen.queryByText(/Demo runs prepared scenarios/)).toBeNull();
  });
});
