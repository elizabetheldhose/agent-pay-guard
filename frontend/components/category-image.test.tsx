// @vitest-environment jsdom
import { fireEvent, render } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { CategoryImage } from "@/components/category-image";
import { categoryImageUrl, versionedImageUrl } from "@/lib/product-image-url";

const versions = vi.hoisted(() => ({}) as Record<string, string>);
vi.mock("@/lib/image-versions.json", () => ({ default: versions }));

describe("category image URLs", () => {
  it("versions /categories/ URLs under a categories/ key, leaving product keys alone", () => {
    const v = { atta: "aaaa1111", "categories/fruits": "bbbb2222" };
    expect(versionedImageUrl("/categories/fruits.webp", v)).toBe("/categories/fruits.webp?v=bbbb2222");
    expect(versionedImageUrl("/products/atta.webp", v)).toBe("/products/atta.webp?v=aaaa1111");
    // A category slug must not pick up a product's hash, or the other way round.
    expect(versionedImageUrl("/categories/atta.webp", v)).toBe("/categories/atta.webp");
    expect(versionedImageUrl("/products/fruits.webp", v)).toBe("/products/fruits.webp");
  });

  it("returns null when a category has no recorded image", () => {
    expect(categoryImageUrl("fruits", { "categories/fruits": "bbbb2222" })).toBe("/categories/fruits.webp?v=bbbb2222");
    expect(categoryImageUrl("household", { "categories/fruits": "bbbb2222" })).toBeNull();
  });
});

describe("CategoryImage", () => {
  beforeEach(() => {
    for (const k of Object.keys(versions)) delete versions[k];
  });

  it("renders the versioned category image, decorative and with sizes", () => {
    versions["categories/fruits"] = "bbbb2222";
    const { container } = render(<CategoryImage slug="fruits" />);
    const img = container.querySelector("img");
    expect(img?.getAttribute("src")).toContain(encodeURIComponent("/categories/fruits.webp?v=bbbb2222"));
    expect(img?.getAttribute("alt")).toBe("");
    expect(img?.getAttribute("sizes")).toContain("98px");
  });

  it("falls back to the basket icon when the category has no image", () => {
    const { container } = render(<CategoryImage slug="household" />);
    expect(container.querySelector("img")).toBeNull();
    expect(container.querySelector("svg")).not.toBeNull();
  });

  it("falls back to the basket icon when the image fails to load", () => {
    versions["categories/fruits"] = "bbbb2222";
    const { container } = render(<CategoryImage slug="fruits" />);
    const img = container.querySelector("img");
    expect(img).not.toBeNull();
    fireEvent.error(img!);
    expect(container.querySelector("img")).toBeNull();
    expect(container.querySelector("svg")).not.toBeNull();
  });
});
