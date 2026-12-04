import { describe, expect, it } from "vitest";
import { ordersHref, ordersQuery, parseOrderFilter } from "@/lib/orders";

describe("the Orders filter", () => {
  it("reads the chip from the URL; anything unknown means All", () => {
    expect(parseOrderFilter("agents")).toBe("agents");
    expect(parseOrderFilter("me")).toBe("me");
    expect(parseOrderFilter("all")).toBe("all");
    expect(parseOrderFilter(null)).toBe("all");
    expect(parseOrderFilter("somebody-else")).toBe("all");
  });

  it("links keep All clean and put the others in ?payer=", () => {
    expect(ordersHref("all")).toBe("/orders");
    expect(ordersHref("agents")).toBe("/orders?payer=agents");
    expect(ordersHref("me")).toBe("/orders?payer=me");
  });

  it("asks the backend for the chosen set, 20 at a time, from the cursor", () => {
    expect(ordersQuery("me", null)).toBe("/api/orders?payer=me&limit=20");
    expect(ordersQuery("all", "123.abc")).toBe("/api/orders?payer=all&limit=20&before=123.abc");
  });
});
