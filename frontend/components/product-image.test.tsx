// @vitest-environment jsdom
import { render } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ProductImage } from "@/components/product-image";
import { versionedImageUrl } from "@/lib/product-image-url";

const versions = vi.hoisted(() => ({}) as Record<string, string>);
vi.mock("@/lib/image-versions.json", () => ({ default: versions }));

function renderedSrc(src: string | null): string | null {
  const { container, unmount } = render(<ProductImage src={src} alt="" sizes="148px" />);
  const url = container.querySelector("img")?.getAttribute("src") ?? null;
  unmount();
  return url;
}

describe("versionedImageUrl", () => {
  it("appends ?v=<hash> for a known slug and leaves other URLs alone", () => {
    const v = { atta: "abc12345" };
    expect(versionedImageUrl("/products/atta.webp", v)).toBe("/products/atta.webp?v=abc12345");
    expect(versionedImageUrl("/products/unknown.webp", v)).toBe("/products/unknown.webp");
    expect(versionedImageUrl("https://example.com/x.webp", v)).toBe("https://example.com/x.webp");
  });
});

describe("ProductImage cache-busting", () => {
  beforeEach(() => {
    for (const k of Object.keys(versions)) delete versions[k];
  });

  it("renders a different URL when the hash changes", () => {
    versions.atta = "aaaaaaaa";
    const first = renderedSrc("/products/atta.webp");
    versions.atta = "bbbbbbbb";
    const second = renderedSrc("/products/atta.webp");

    expect(first).toContain(encodeURIComponent("?v=aaaaaaaa"));
    expect(second).toContain(encodeURIComponent("?v=bbbbbbbb"));
    expect(first).not.toBe(second);
  });

  it("renders the plain path when no hash exists", () => {
    const url = renderedSrc("/products/atta.webp");
    expect(url).toContain(encodeURIComponent("/products/atta.webp"));
    expect(url).not.toContain(encodeURIComponent("?v="));
  });

  it("renders the placeholder, not an image, when there is no src", () => {
    expect(renderedSrc(null)).toBeNull();
  });
});
