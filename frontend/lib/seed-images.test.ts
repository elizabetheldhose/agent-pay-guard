import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";

const seedFile = path.resolve(__dirname, "../../backend/src/main/resources/seed/products.json");
const publicDir = path.resolve(__dirname, "../public");

describe("seed product images", () => {
  const products: { slug: string; imageUrl: string | null }[] = JSON.parse(
    fs.readFileSync(seedFile, "utf8"),
  );

  it("every non-null imageUrl is a /products/ path to a file that exists in public/", () => {
    const withImage = products.filter((p) => p.imageUrl !== null);
    expect(withImage.length).toBeGreaterThan(0);
    for (const p of withImage) {
      expect(p.imageUrl, p.slug).toMatch(/^\/products\/[a-z0-9-]+\.webp$/);
      expect(fs.existsSync(path.join(publicDir, p.imageUrl!)), `${p.slug} -> ${p.imageUrl}`).toBe(true);
    }
  });
});
