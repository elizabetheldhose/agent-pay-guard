// @vitest-environment jsdom
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SearchBox } from "@/components/search/search-box";
import type { ProductListDto } from "@/lib/api";

const router = vi.hoisted(() => ({ push: vi.fn() }));
vi.mock("next/navigation", () => ({ useRouter: () => router }));

function product(id: number, name: string): ProductListDto {
  return {
    id,
    slug: name.toLowerCase().replace(/\s+/g, "-"),
    name,
    categorySlug: "vegetables",
    categoryName: "Vegetables",
    unitLabel: "1 kg",
    pricePaise: 3000,
    mrpPaise: null,
    imageUrl: null,
    stockQty: 5,
    rating: 4.5,
    ratingCount: 10,
  };
}

const TOMATO = product(1, "Tomato");
const POTATO = product(2, "Potato");

/** One request the box made. The test decides when it is answered. */
interface Call {
  url: string;
  signal: AbortSignal;
  respond: (items: ProductListDto[]) => Promise<void>;
  fail: () => Promise<void>;
}

let calls: Call[];
let rejectOnAbort: boolean;

beforeEach(() => {
  vi.useFakeTimers();
  // Testing Library only recognises Jest's fake timers; without this shim its async helpers wait on a
  // faked setTimeout forever. Vitest's clock is the same kind, so a one-method shim is enough.
  vi.stubGlobal("jest", {
    advanceTimersByTime: (ms: number) => vi.advanceTimersByTime(ms),
  });
  calls = [];
  rejectOnAbort = true;
  router.push.mockReset();
  vi.stubGlobal(
    "fetch",
    vi.fn(
      (url: string, init: RequestInit) =>
        new Promise((resolve, reject) => {
          const signal = init.signal as AbortSignal;
          signal.addEventListener("abort", () => {
            if (rejectOnAbort) reject(new DOMException("Aborted", "AbortError"));
          });
          calls.push({
            url,
            signal,
            respond: (items) =>
              act(async () => {
                resolve({
                  ok: true,
                  status: 200,
                  json: async () => ({ content: items }),
                });
              }),
            fail: () =>
              act(async () => {
                resolve({ ok: false, status: 500, json: async () => ({}) });
              }),
          });
        }),
    ),
  );
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

// delay: null skips user-event's own timers, so fake timers only ever move when a test says so.
const setup = () => userEvent.setup({ delay: null });
const input = () => screen.getByRole("combobox");
const wait = (ms: number) =>
  act(async () => {
    vi.advanceTimersByTime(ms);
  });
const options = () => screen.queryAllByRole("option");

/** Types a query, waits out the debounce, and answers the request. */
async function typeAndAnswer(
  user: ReturnType<typeof setup>,
  text: string,
  items: ProductListDto[],
) {
  await user.type(input(), text);
  await wait(250);
  await calls[calls.length - 1].respond(items);
}

describe("SearchBox requests", () => {
  it("makes one request for fast typing, after the 250 ms pause", async () => {
    const user = setup();
    render(<SearchBox />);

    await user.type(input(), "tomato");
    await wait(249);
    expect(calls).toHaveLength(0);

    await wait(1);
    expect(calls).toHaveLength(1);
    expect(calls[0].url).toBe("/api/products?q=tomato&size=6");
  });

  it("makes no request below two characters", async () => {
    const user = setup();
    render(<SearchBox />);

    await user.type(input(), "t");
    await wait(1000);
    await user.clear(input());
    await user.type(input(), "  t ");
    await wait(1000);

    expect(calls).toHaveLength(0);
    expect(screen.queryByText(/Searching/)).toBeNull();
  });

  it("aborts the earlier request and ignores its late answer", async () => {
    const user = setup();
    render(<SearchBox />);

    await user.type(input(), "to");
    await wait(250);
    const stale = calls[0];

    await user.type(input(), "m");
    expect(stale.signal.aborted).toBe(true);
    await wait(250);
    expect(calls).toHaveLength(2);

    await calls[1].respond([TOMATO]);
    await stale.respond([POTATO]);

    expect(options().map((option) => option.textContent)).toEqual([
      expect.stringContaining("Tomato"),
      expect.stringContaining("See all results for “tom”"),
    ]);
    expect(screen.queryByText(/Potato/)).toBeNull();
  });

  it("drops a stale answer even when the network ignores the abort", async () => {
    rejectOnAbort = false;
    const user = setup();
    render(<SearchBox />);

    await user.type(input(), "to");
    await wait(250);
    await user.type(input(), "m");
    await wait(250);

    // The newer answer arrives first, the stale one last: it must not win.
    await calls[1].respond([TOMATO]);
    await calls[0].respond([POTATO]);

    expect(screen.getByText("Tomato")).toBeTruthy();
    expect(screen.queryByText("Potato")).toBeNull();
  });
});

describe("SearchBox states", () => {
  it("shows Searching… while waiting and No matches for an empty answer", async () => {
    const user = setup();
    render(<SearchBox />);

    await user.type(input(), "laptop");
    await wait(250);
    expect(screen.getAllByText("Searching…").length).toBeGreaterThan(0);

    await calls[0].respond([]);
    expect(screen.getByText("No matches for “laptop”.")).toBeTruthy();
    expect(input().getAttribute("aria-expanded")).toBe("false");
  });

  it("shows an error but still searches on Enter", async () => {
    const user = setup();
    render(<SearchBox />);

    await user.type(input(), "milk");
    await wait(250);
    await calls[0].fail();
    expect(screen.getByText("Couldn’t load suggestions. Press Enter to search.")).toBeTruthy();

    await user.keyboard("{Enter}");
    expect(router.push).toHaveBeenCalledWith("/search?q=milk");
  });

  it("is a labelled combobox with a listbox of options", async () => {
    const user = setup();
    render(<SearchBox />);
    expect(screen.getByRole("search")).toBeTruthy();
    expect(input().getAttribute("aria-autocomplete")).toBe("list");
    expect(input().getAttribute("aria-expanded")).toBe("false");

    await typeAndAnswer(user, "to", [TOMATO, POTATO]);

    expect(input().getAttribute("aria-expanded")).toBe("true");
    const listbox = screen.getByRole("listbox");
    expect(input().getAttribute("aria-controls")).toBe(listbox.id);
    expect(options()).toHaveLength(3); // two products and "See all results"
  });

  it("pre-fills the query without fetching suggestions", async () => {
    render(<SearchBox initialQuery="tomato" />);
    await wait(1000);

    expect((input() as HTMLInputElement).value).toBe("tomato");
    expect(calls).toHaveLength(0);
  });
});

describe("SearchBox keyboard and pointer", () => {
  it("moves through the options with the arrow keys, wrapping at both ends", async () => {
    const user = setup();
    render(<SearchBox />);
    await typeAndAnswer(user, "to", [TOMATO, POTATO]);

    const active = () => input().getAttribute("aria-activedescendant");
    const selected = () =>
      options().findIndex((o) => o.getAttribute("aria-selected") === "true");

    expect(active()).toBeNull();
    await user.keyboard("{ArrowDown}");
    expect(selected()).toBe(0);
    expect(active()).toBe(options()[0].id);
    await user.keyboard("{ArrowDown}{ArrowDown}");
    expect(selected()).toBe(2);
    await user.keyboard("{ArrowDown}");
    expect(selected()).toBe(0); // wraps to the top
    await user.keyboard("{ArrowUp}");
    expect(selected()).toBe(2); // and back to the bottom
  });

  it("Enter on a suggestion opens its product page", async () => {
    const user = setup();
    render(<SearchBox />);
    await typeAndAnswer(user, "to", [TOMATO, POTATO]);

    await user.keyboard("{ArrowDown}{ArrowDown}{Enter}");

    expect(router.push).toHaveBeenCalledTimes(1);
    expect(router.push).toHaveBeenCalledWith("/product/potato");
  });

  it("Enter on See all results, or with nothing highlighted, opens /search", async () => {
    const user = setup();
    render(<SearchBox />);
    await typeAndAnswer(user, "to", [TOMATO, POTATO]);

    await user.keyboard("{Enter}");
    expect(router.push).toHaveBeenLastCalledWith("/search?q=to");

    await user.keyboard("{ArrowUp}{Enter}"); // wraps to See all results
    expect(router.push).toHaveBeenLastCalledWith("/search?q=to");
    expect(router.push).toHaveBeenCalledTimes(2);
  });

  it("encodes the query when it opens /search", async () => {
    const user = setup();
    render(<SearchBox />);

    await user.type(input(), "milk & eggs{Enter}");

    expect(router.push).toHaveBeenCalledWith("/search?q=milk%20%26%20eggs");
  });

  it("Escape closes the list, and a second Escape clears the box", async () => {
    const user = setup();
    render(<SearchBox />);
    await typeAndAnswer(user, "to", [TOMATO]);
    expect(options()).toHaveLength(2);

    await user.keyboard("{Escape}");
    expect(input().getAttribute("aria-expanded")).toBe("false");
    expect((input() as HTMLInputElement).value).toBe("to");

    await user.keyboard("{Escape}");
    expect((input() as HTMLInputElement).value).toBe("");
  });

  it("closes when the pointer goes down outside the box", async () => {
    const user = setup();
    render(
      <div>
        <SearchBox />
        <button type="button">elsewhere</button>
      </div>,
    );
    await typeAndAnswer(user, "to", [TOMATO]);
    expect(input().getAttribute("aria-expanded")).toBe("true");

    await user.click(screen.getByRole("button", { name: "elsewhere" }));

    expect(input().getAttribute("aria-expanded")).toBe("false");
  });

  it("clicking a suggestion opens its product page", async () => {
    const user = setup();
    render(<SearchBox />);
    await typeAndAnswer(user, "to", [TOMATO, POTATO]);

    await user.click(options()[1]);

    expect(router.push).toHaveBeenCalledWith("/product/potato");
  });
});

describe("SearchBox shortcut", () => {
  function platform(name: string) {
    vi.spyOn(window.navigator, "platform", "get").mockReturnValue(name);
  }

  it("Ctrl+K focuses the box on Windows and Linux, and the hint says Ctrl K", () => {
    platform("Win32");
    render(<SearchBox />);
    expect(screen.getByText("Ctrl K")).toBeTruthy();
    expect(document.activeElement).not.toBe(input());

    const event = new KeyboardEvent("keydown", {
      key: "k",
      ctrlKey: true,
      bubbles: true,
      cancelable: true,
    });
    document.body.dispatchEvent(event);

    expect(document.activeElement).toBe(input());
    expect(event.defaultPrevented).toBe(true);
  });

  it("Command+K focuses the box on Mac, and the hint says ⌘ K", () => {
    platform("MacIntel");
    render(<SearchBox />);
    expect(screen.getByText("⌘ K")).toBeTruthy();

    // Ctrl+K is not the Mac shortcut.
    fireEvent.keyDown(document.body, { key: "k", ctrlKey: true });
    expect(document.activeElement).not.toBe(input());

    fireEvent.keyDown(document.body, { key: "k", metaKey: true });
    expect(document.activeElement).toBe(input());
  });

  it("does not steal the key while the shopper types in another field", () => {
    platform("Win32");
    render(
      <div>
        <textarea aria-label="Notes" />
        <SearchBox />
      </div>,
    );
    const notes = screen.getByRole("textbox", { name: "Notes" });
    notes.focus();

    const event = new KeyboardEvent("keydown", {
      key: "k",
      ctrlKey: true,
      bubbles: true,
      cancelable: true,
    });
    notes.dispatchEvent(event);

    expect(document.activeElement).toBe(notes);
    expect(event.defaultPrevented).toBe(false);
  });

  it("ignores other keys and other modifiers", () => {
    platform("Win32");
    render(<SearchBox />);

    fireEvent.keyDown(document.body, { key: "j", ctrlKey: true });
    fireEvent.keyDown(document.body, { key: "k" });
    fireEvent.keyDown(document.body, { key: "k", ctrlKey: true, shiftKey: true });

    expect(document.activeElement).not.toBe(input());
  });
});
