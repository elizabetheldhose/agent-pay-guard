import { describe, expect, it } from "vitest";
import { pluralize } from "@/lib/plural";

describe("pluralize", () => {
  it("uses the singular only for exactly one", () => {
    expect(pluralize(1, "product")).toBe("1 product");
    expect(pluralize(0, "product")).toBe("0 products");
    expect(pluralize(2, "product")).toBe("2 products");
  });
  it("accepts an irregular plural", () => {
    expect(pluralize(1, "entry", "entries")).toBe("1 entry");
    expect(pluralize(3, "entry", "entries")).toBe("3 entries");
  });
});
