// Composes one 600x600 category image per category into frontend/public/categories/<slug>.webp:
// two product cutouts on a pure white canvas, a larger one in front and a smaller one raised behind it,
// with the same soft shadow as the product images. The pair is scaled so its longer side is GROUP_FILL of
// the canvas and its bounding box is centred on the canvas, identically for every category.
// Picks: manifest.categoryProducts[slug] (first two) if set, else the 2 most popular products
// (ratingCount, then rating: the backend "popular" order) that have a cutout and are not in manifest.skipCutout.
// Usage: node categories.mjs [slug ...]
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import sharp from "sharp";
import { encode, shadowLayer } from "./compose-lib.mjs";

const here = path.dirname(fileURLToPath(import.meta.url));
const seedDir = path.join(here, "..", "..", "backend", "src", "main", "resources", "seed");
const cutDir = path.join(here, "cutouts");
const outDir = path.join(here, "..", "..", "frontend", "public", "categories");
const manifest = JSON.parse(fs.readFileSync(path.join(here, "manifest.json"), "utf8"));
const categories = JSON.parse(fs.readFileSync(path.join(seedDir, "categories.json"), "utf8"));
const products = JSON.parse(fs.readFileSync(path.join(seedDir, "products.json"), "utf8"));

const SIZE = 600;
const MAX_BYTES = 60 * 1024;
const GROUP_FILL = 0.85; // the pair's longer side, as a share of the canvas
// One layout for the whole set (design units, scaled together to hit GROUP_FILL):
const FRONT_BOX = { w: 370, h: 520 }; // max size of the front item
const BACK_BOX = { w: 270, h: 400 }; // max size of the back item
const OVERLAP = 0.3; // horizontal overlap, as a share of the narrower item's width
const RAISE = 60; // the back item's base sits this much higher than the front item's

const hasCutout = (slug) => fs.existsSync(path.join(cutDir, `${slug}.png`)) && !(manifest.skipCutout ?? []).includes(slug);
const popular = (a, b) => b.ratingCount - a.ratingCount || b.rating - a.rating || a.slug.localeCompare(b.slug);

function pickProducts(category) {
  const inCategory = products.filter((p) => p.categorySlug === category.slug && p.active !== false);
  const override = manifest.categoryProducts?.[category.slug];
  if (override) {
    for (const slug of override) {
      const p = inCategory.find((x) => x.slug === slug);
      if (!p) throw new Error(`categoryProducts.${category.slug}: "${slug}" is not an active product in that category`);
      if (!hasCutout(slug)) throw new Error(`categoryProducts.${category.slug}: "${slug}" has no usable cutout`);
    }
    return override.slice(0, 2);
  }
  return inCategory.filter((p) => hasCutout(p.slug)).sort(popular).slice(0, 2).map((p) => p.slug);
}

const resized = async (slug, box, s) =>
  sharp(path.join(cutDir, `${slug}.png`)).resize(Math.round(box.w * s), Math.round(box.h * s), { fit: "inside" }).png().toBuffer({ resolveWithObject: true });

// Positions the items relative to each other (front bottom at y=0) and returns the group's bounding box.
function arrange(front, back) {
  const items = { front: { left: 0, top: -front.h, w: front.w, h: front.h } };
  if (back) {
    const overlap = OVERLAP * Math.min(front.w, back.w);
    const raise = RAISE * (front.h / FRONT_BOX.h); // keeps the stagger proportional to the scale
    items.back = { left: front.w - overlap, top: -raise - back.h, w: back.w, h: back.h };
  }
  const all = Object.values(items);
  const x0 = Math.min(...all.map((i) => i.left));
  const x1 = Math.max(...all.map((i) => i.left + i.w));
  const y0 = Math.min(...all.map((i) => i.top));
  const y1 = Math.max(...all.map((i) => i.top + i.h));
  return { items, x0, y0, w: x1 - x0, h: y1 - y0 };
}

async function compose(picks) {
  const [frontSlug, backSlug] = picks;
  const build = async (s) => {
    const f = await resized(frontSlug, FRONT_BOX, s);
    const b = backSlug ? await resized(backSlug, BACK_BOX, s) : null;
    return {
      f,
      b,
      g: arrange({ w: f.info.width, h: f.info.height }, b && { w: b.info.width, h: b.info.height }),
    };
  };
  // Pass 1 measures the pair at design size; pass 2 rebuilds it scaled so its longer side is GROUP_FILL.
  const first = await build(1);
  const s = (SIZE * GROUP_FILL) / Math.max(first.g.w, first.g.h);
  const { f, b, g } = await build(s);
  // Centre the combined bounding box on the canvas.
  const dx = Math.round((SIZE - g.w) / 2 - g.x0);
  const dy = Math.round((SIZE - g.h) / 2 - g.y0);
  const boxes = {};
  const layers = [];
  const add = async (key, img) => {
    const i = g.items[key];
    const left = Math.round(i.left + dx);
    const top = Math.round(i.top + dy);
    if (manifest.shadow !== false) layers.push({ input: await shadowLayer(SIZE, left, top, i.w, i.h), left: 0, top: 0 });
    layers.push({ input: img.data, left, top });
    boxes[key] = { left, top, w: i.w, h: i.h };
  };
  // Back item first so the front item overlaps it.
  if (b) await add("back", b);
  await add("front", f);
  const png = await sharp({ create: { width: SIZE, height: SIZE, channels: 3, background: "#ffffff" } }).composite(layers).png().toBuffer();
  return { png, boxes, group: { w: g.w, h: g.h } };
}

// Group extent as a share of the canvas, and item widths at the real home-page tile size.
const TILE_PX = 98;
function describe({ boxes, group }) {
  const px = (w) => Math.round((w * TILE_PX) / SIZE);
  const pct = (v) => Math.round((v / SIZE) * 100);
  return `group ${pct(group.w)}%w ${pct(group.h)}%h, 1x widths: front ${px(boxes.front.w)}px, back ${boxes.back ? px(boxes.back.w) + "px" : "-"}`;
}

{
  const only = process.argv.slice(2).filter((a) => !a.startsWith("--"));
  fs.mkdirSync(outDir, { recursive: true });
  const known = new Set(categories.map((c) => c.slug));
  for (const f of fs.readdirSync(outDir).filter((n) => n.endsWith(".webp"))) {
    if (!known.has(f.slice(0, -5))) {
      fs.rmSync(path.join(outDir, f));
      console.log(`removed stale ${f}`);
    }
  }
  const picksBySlug = {};
  for (const category of categories.filter((c) => !only.length || only.includes(c.slug))) {
    const dest = path.join(outDir, `${category.slug}.webp`);
    const picks = pickProducts(category);
    picksBySlug[category.slug] = picks;
    if (!picks.length) {
      fs.rmSync(dest, { force: true });
      console.log(`${category.slug}: no usable cutouts, no image (frontend falls back to the basket icon)`);
      continue;
    }
    const result = await compose(picks);
    const { out, q } = await encode(result.png, MAX_BYTES);
    fs.writeFileSync(dest, out);
    console.log(`${category.slug}: ${picks.join(" + ")}  ${(out.length / 1024).toFixed(1)} KB q${q}  [${describe(result)}]${out.length > MAX_BYTES ? "  OVER 60 KB" : ""}`);
  }
  // Derived data for contact-sheet.mjs (cutouts/ is gitignored).
  fs.writeFileSync(path.join(cutDir, "category-picks.json"), JSON.stringify(picksBySlug, null, 2) + "\n");
}
