import { afterEach, describe, expect, it, vi } from "vitest";
import {
  isApplePlatform,
  productPageUrl,
  searchPageUrl,
  shortcutHint,
  suggestionsUrl,
} from "@/lib/search";

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("search URLs", () => {
  it("trims and encodes the query for the results page", () => {
    expect(searchPageUrl("  tomato  ")).toBe("/search?q=tomato");
    expect(searchPageUrl("milk & eggs")).toBe("/search?q=milk%20%26%20eggs");
    expect(searchPageUrl("70%")).toBe("/search?q=70%25");
  });

  it("asks for six suggestions", () => {
    expect(suggestionsUrl(" tomoto ")).toBe("/api/products?q=tomoto&size=6");
    expect(suggestionsUrl("a&b")).toBe("/api/products?q=a%26b&size=6");
  });

  it("encodes a product slug", () => {
    expect(productPageUrl("red-onion")).toBe("/product/red-onion");
    expect(productPageUrl("a/b")).toBe("/product/a%2Fb");
  });
});

describe("shortcut hint", () => {
  it("says Command-K on Apple platforms and Ctrl K elsewhere", () => {
    vi.stubGlobal("navigator", { platform: "MacIntel" });
    expect(isApplePlatform()).toBe(true);
    expect(shortcutHint()).toBe("⌘ K");

    vi.stubGlobal("navigator", { platform: "iPhone" });
    expect(isApplePlatform()).toBe(true);

    vi.stubGlobal("navigator", { platform: "Win32" });
    expect(isApplePlatform()).toBe(false);
    expect(shortcutHint()).toBe("Ctrl K");

    vi.stubGlobal("navigator", { platform: "Linux x86_64" });
    expect(shortcutHint()).toBe("Ctrl K");
  });

  it("prefers the modern userAgentData platform when it exists", () => {
    vi.stubGlobal("navigator", {
      platform: "Win32",
      userAgentData: { platform: "macOS" },
    });
    expect(isApplePlatform()).toBe(true);
  });
});
