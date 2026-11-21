// Renders processed products into one labelled grid: contact-sheet.webp (gitignored).
// Usage: node contact-sheet.mjs [--originals] [slug ...]
// --originals shows the raw photo next to each result.
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import sharp from "sharp";

const here = path.dirname(fileURLToPath(import.meta.url));
const prodDir = path.join(here, "..", "..", "frontend", "public", "products");
const rawDir = path.join(here, "raw");
const originals = process.argv.includes("--originals");
const only = process.argv.slice(2).filter((a) => !a.startsWith("--"));
const slugs = fs.readdirSync(prodDir).filter((f) => f.endsWith(".webp")).map((f) => f.slice(0, -5)).filter((s) => !only.length || only.includes(s)).sort();

const T = 360;
const LABEL = 34;
const GAP = 12;
const cellW = originals ? T * 2 + GAP : T;
const cols = originals ? Math.min(3, slugs.length) : Math.min(6, slugs.length);
const rows = Math.ceil(slugs.length / cols);
const W = cols * (cellW + GAP) + GAP;
const H = rows * (T + LABEL + GAP) + GAP;
const esc = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;");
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
  const label = `${esc(slugs[i])}${originals ? "   (original | result)" : ""}`;
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${cellW}" height="${LABEL}"><text x="${cellW / 2}" y="23" font-family="Arial,sans-serif" font-size="18" text-anchor="middle" fill="#222">${label}</text></svg>`;
  layers.push({ input: Buffer.from(svg), left: x, top: y + T });
}
const out = path.join(here, "contact-sheet.webp");
// Light grey page so the white result tiles stay distinguishable.
await sharp({ create: { width: W, height: H, channels: 3, background: "#dcdcdc" } }).composite(layers).webp({ quality: 85 }).toFile(out);
console.log(`contact sheet: ${out} (${slugs.length} products)`);
