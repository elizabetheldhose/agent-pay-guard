import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import imageVersions from "@/lib/image-versions.json";

// Guard: every category in the backend seed either has a composed image under public/categories or is
// intentionally left on the basket-icon fallback (manifest.categoryFallback). Keeps the home page tiles,
// the seed and the image pipeline from drifting apart.
const root = path.resolve(__dirname, "..", "..");
const readJson = <T>(...parts: string[]): T =>
  JSON.parse(fs.readFileSync(path.join(root, ...parts), "utf8")) as T;

const categories = readJson<{ slug: string }[]>("backend", "src", "main", "resources", "seed", "categories.json");
const products = readJson<{ slug: string; categorySlug: string }[]>("backend", "src", "main", "resources", "seed", "products.json");
const manifest = readJson<{
  categoryProducts?: Record<string, string[]>;
  categoryFallback?: string[];
}>("tools", "product-images", "manifest.json");
const imageDir = path.join(root, "frontend", "public", "categories");
const fallback = manifest.categoryFallback ?? [];
const versions = imageVersions as Record<string, string>;
const MAX_BYTES = 60 * 1024;
const fileFor = (slug: string) => path.join(imageDir, `${slug}.webp`);

describe("category images", () => {
  it("reads the seed", () => {
    expect(categories.length).toBeGreaterThan(0);
  });

  describe.each(categories.map((c) => c.slug))("%s", (slug) => {
    if (fallback.includes(slug)) {
      it("is intentionally on the fallback icon, so it has no image", () => {
        expect(fs.existsSync(fileFor(slug))).toBe(false);
        expect(versions[`categories/${slug}`]).toBeUndefined();
      });
      return;
    }

    it("has an image under 60 KB", () => {
      expect(fs.existsSync(fileFor(slug)), `missing public/categories/${slug}.webp; run tools/product-images/run.mjs or add "${slug}" to categoryFallback`).toBe(true);
      expect(fs.statSync(fileFor(slug)).size).toBeLessThanOrEqual(MAX_BYTES);
    });

    it("has an up-to-date cache-busting hash", () => {
      const hash = crypto.createHash("sha1").update(fs.readFileSync(fileFor(slug))).digest("hex").slice(0, 8);
      expect(versions[`categories/${slug}`], "run: node tools/product-images/run.mjs --versions-only").toBe(hash);
    });
  });

  it("only lists real categories in categoryFallback", () => {
    const slugs = categories.map((c) => c.slug);
    expect(fallback.filter((s) => !slugs.includes(s))).toEqual([]);
  });

  it("has no image files for unknown categories", () => {
    const slugs = categories.map((c) => c.slug);
    const files = fs.existsSync(imageDir) ? fs.readdirSync(imageDir).filter((f) => f.endsWith(".webp")) : [];
    expect(files.filter((f) => !slugs.includes(f.slice(0, -5)))).toEqual([]);
  });

  it("only overrides category products with products from that category", () => {
    const bad = Object.entries(manifest.categoryProducts ?? {}).flatMap(([category, list]) =>
      list.filter((slug) => products.find((p) => p.slug === slug)?.categorySlug !== category).map((slug) => `${category}: ${slug}`),
    );
    expect(bad).toEqual([]);
  });
});
