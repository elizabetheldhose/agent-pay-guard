// Renders processed products and category images into one labelled grid: contact-sheet.webp (gitignored).
// Usage: node contact-sheet.mjs [--originals] [--categories] [slug ...]
// --originals shows the raw photo next to each product result.
// --categories shows only the category block. Each category is shown large and at real home-page tile
// size (~98px wide, with its label), so readability can be judged.
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import sharp from "sharp";

const here = path.dirname(fileURLToPath(import.meta.url));
const prodDir = path.join(here, "..", "..", "frontend", "public", "products");
const catDir = path.join(here, "..", "..", "frontend", "public", "categories");
const seedFile = path.join(here, "..", "..", "backend", "src", "main", "resources", "seed", "categories.json");
const picksFile = path.join(here, "cutouts", "category-picks.json");
const rawDir = path.join(here, "raw");
const originals = process.argv.includes("--originals");
const categoriesOnly = process.argv.includes("--categories");
const only = process.argv.slice(2).filter((a) => !a.startsWith("--"));
const slugs = categoriesOnly
  ? []
  : fs.readdirSync(prodDir).filter((f) => f.endsWith(".webp")).map((f) => f.slice(0, -5)).filter((s) => !only.length || only.includes(s)).sort();

const T = 360;
const LABEL = 34;
const GAP = 12;
const esc = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;");
const text = (w, h, x, y, size, s, fill = "#222", weight = "normal") =>
  Buffer.from(`<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}"><text x="${x}" y="${y}" font-family="Arial,sans-serif" font-size="${size}" font-weight="${weight}" text-anchor="middle" fill="${fill}">${esc(s)}</text></svg>`);

// ---- products block ----
const cellW = originals ? T * 2 + GAP : T;
const cols = slugs.length ? (originals ? Math.min(3, slugs.length) : Math.min(6, slugs.length)) : 0;
const rows = slugs.length ? Math.ceil(slugs.length / cols) : 0;
const prodW = cols ? cols * (cellW + GAP) + GAP : 0;
const prodH = rows ? rows * (T + LABEL + GAP) + GAP : 0;
const layers = [];
for (let i = 0; i < slugs.length; i++) {
  const x = GAP + (i % cols) * (cellW + GAP);
  const y = GAP + Math.floor(i / cols) * (T + LABEL + GAP);
  if (originals) {
    const rf = fs.readdirSync(rawDir).find((f) => path.parse(f).name === slugs[i]);
    if (rf) {
      layers.push({ input: await sharp(path.join(rawDir, rf)).rotate().resize(T, T, { fit: "contain", background: "#e8e8e8" }).png().toBuffer(), left: x, top: y });
    }
  }
  layers.push({ input: await sharp(path.join(prodDir, `${slugs[i]}.webp`)).resize(T, T).png().toBuffer(), left: x + (originals ? T + GAP : 0), top: y });
  layers.push({ input: text(cellW, LABEL, cellW / 2, 23, 18, `${slugs[i]}${originals ? "   (original | result)" : ""}`), left: x, top: y + T });
}

// ---- categories block ----
const categories = fs.existsSync(seedFile) ? JSON.parse(fs.readFileSync(seedFile, "utf8")) : [];
const picks = fs.existsSync(picksFile) ? JSON.parse(fs.readFileSync(picksFile, "utf8")) : {};
const TILE_W = 98; // real home-page tile width at max-w-md
const TILE_H = TILE_W + 34; // image + label area
const PANEL_W = 210; // fits the 2x tile (196px)
const catCellW = T + GAP + PANEL_W + GAP;
const catRowH = Math.max(T + LABEL, TILE_H * 3 + 64) + GAP;
const TITLE_H = 40;
const catBlocks = [{ dir: catDir, title: "Category images (public/categories)" }]
  .map((blk) => ({ ...blk, list: categories.filter((c) => fs.existsSync(path.join(blk.dir, `${c.slug}.webp`)) && (!only.length || !categoriesOnly || only.includes(c.slug))) }))
  .filter((blk) => blk.list.length);
const withImage = catBlocks[0]?.list ?? [];
const catCols = Math.min(3, Math.max(1, withImage.length));
const catW = catBlocks.length ? catCols * (catCellW + GAP) + GAP : 0;
let cursor = prodH ? prodH + 24 : 0;
for (const blk of catBlocks) {
  layers.push({ input: text(catW, TITLE_H, catW / 2, 28, 22, blk.title, "#222", "bold"), left: 0, top: cursor });
  const top0 = cursor + TITLE_H;
  for (let i = 0; i < blk.list.length; i++) {
    const c = blk.list[i];
    const x = GAP + (i % catCols) * (catCellW + GAP);
    const y = top0 + GAP + Math.floor(i / catCols) * catRowH;
    const file = path.join(blk.dir, `${c.slug}.webp`);
    layers.push({ input: await sharp(file).resize(T, T).png().toBuffer(), left: x, top: y });
    // Real size: a mock of the actual tile (rounded white card, image on top, label under it), 1x then 2x scale.
    const tile = async (scale) => {
      const w = TILE_W * scale;
      const h = TILE_H * scale;
      const img = await sharp(file).resize(w, w).png().toBuffer();
      const label = text(w, h - w, w / 2, 20 * scale, 11 * scale, c.name, "#121410", "bold");
      const card = Buffer.from(`<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}"><rect x="0.5" y="0.5" width="${w - 1}" height="${h - 1}" rx="${16 * scale}" fill="none" stroke="#d9d9d9"/></svg>`);
      const mask = Buffer.from(`<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}"><rect width="${w}" height="${h}" rx="${16 * scale}"/></svg>`);
      const inner = await sharp({ create: { width: w, height: h, channels: 4, background: "#ffffff" } })
        .composite([{ input: img, left: 0, top: 0 }, { input: label, left: 0, top: w }])
        .png().toBuffer();
      const clipped = await sharp(inner).composite([{ input: mask, blend: "dest-in" }]).png().toBuffer();
      return sharp(clipped).composite([{ input: card, left: 0, top: 0 }]).png().toBuffer();
    };
    const px = x + T + GAP;
    layers.push({ input: await tile(1), left: px, top: y });
    layers.push({ input: text(PANEL_W, 20, PANEL_W / 2, 14, 12, "real size (1x)", "#555"), left: px, top: y + TILE_H + 4 });
    layers.push({ input: await tile(2), left: px, top: y + TILE_H + 30 });
    layers.push({ input: text(PANEL_W, 20, PANEL_W / 2, 14, 12, "2x screens", "#555"), left: px, top: y + TILE_H + 30 + TILE_H * 2 + 4 });
    const pk = (picks[c.slug] ?? []).join(" + ");
    layers.push({ input: text(T, LABEL, T / 2, 23, 12, `${c.slug}: ${pk}`), left: x, top: y + T });
  }
  cursor = top0 + GAP + Math.ceil(blk.list.length / catCols) * catRowH + 16;
}
const catH = catBlocks.length ? cursor - (prodH ? prodH + 24 : 0) : 0;

const W = Math.max(prodW, catW, 1);
const H = Math.max(prodH + (catH ? 24 + catH : 0), 1);
const out = path.join(here, "contact-sheet.webp");
// Light grey page so the white result tiles stay distinguishable.
await sharp({ create: { width: W, height: H, channels: 3, background: "#dcdcdc" } }).composite(layers).webp({ quality: 85 }).toFile(out);
console.log(`contact sheet: ${out} (${slugs.length} products, ${withImage.length} categories)`);
