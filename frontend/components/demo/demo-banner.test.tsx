// @vitest-environment jsdom
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { DemoBanner } from "@/components/demo/demo-banner";
import { DemoProvider } from "@/components/demo/demo-provider";

function serve(config: unknown, status = 200) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () => new Response(JSON.stringify(config), { status, headers: { "Content-Type": "application/json" } })),
  );
}

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("the demo banner", () => {
  it("tells visitors this is a demo store with no real money and 24-hour deletion", async () => {
    serve({ demo: true, videoUrl: null });
    render(
      <DemoProvider>
        <DemoBanner />
      </DemoProvider>,
    );

    expect((await screen.findByRole("note")).textContent).toBe(
      "Demo store — no real money, data deleted after 24 hours.",
    );
  });

  it("is absent outside the demo, and while the server has not answered yet", async () => {
    serve({ demo: false, videoUrl: null });
    render(
      <DemoProvider>
        <DemoBanner />
      </DemoProvider>,
    );

    expect(screen.queryByRole("note")).toBeNull();
    await Promise.resolve();
    expect(screen.queryByRole("note")).toBeNull();
  });
});
