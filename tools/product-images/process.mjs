// Composes store images (800x800 WebP, pure white, product ~70%) into frontend/public/products/<slug>.webp.
// Uses cutouts/<slug>.png (from cutout.py) when present and the slug is not in manifest.skipCutout;
// otherwise falls back to the border-trim path on the raw photo.
// Usage: node process.mjs [--force] [--no-shadow] [slug ...]
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import sharp from "sharp";

const here = path.dirname(fileURLToPath(import.meta.url));
const rawDir = path.join(here, "raw");
const cutDir = path.join(here, "cutouts");
const outDir = path.join(here, "..", "..", "frontend", "public", "products");
const seedFile = path.join(here, "..", "..", "backend", "src", "main", "resources", "seed", "products.json");
const csvFile = path.join(here, "credits.csv");
const manifest = JSON.parse(fs.readFileSync(path.join(here, "manifest.json"), "utf8"));

const SIZE = 800;
const FILL = 0.7;
const MAX_BYTES = 80 * 1024;
const force = process.argv.includes("--force");
const shadowOn = manifest.shadow !== false && !process.argv.includes("--no-shadow");
const only = process.argv.slice(2).filter((a) => !a.startsWith("--"));

const slugs = JSON.parse(fs.readFileSync(seedFile, "utf8")).map((p) => p.slug).filter((s) => !only.length || only.includes(s));
const rawFiles = fs.readdirSync(rawDir).filter((f) => /\.(jpe?g|png|webp|avif|tiff?)$/i.test(f));
const rawBySlug = new Map(rawFiles.map((f) => [path.parse(f).name, f]));

if (!fs.existsSync(csvFile)) {
  fs.writeFileSync(csvFile, ["slug,photographer,unsplash_url", ...[...rawBySlug.keys()].sort().map((s) => `${s},,`)].join("\n") + "\n");
  console.log(`created credits.csv with ${rawBySlug.size} rows`);
}

async function encode(buf) {
  let q = 88;
  let out;
  for (; q >= 40; q -= 6) {
    out = await sharp(buf).webp({ quality: q, effort: 6 }).toBuffer();
    if (out.length <= MAX_BYTES) break;
  }
  return { out, q };
}

// The same soft contact shadow for every image: a blurred ellipse under the product's base.
async function shadowLayer(left, top, w, h) {
  const rx = w * 0.34;
  const ry = Math.max(6, w * 0.035);
  const cy = Math.min(SIZE - ry - 12, top + h - ry * 0.3);
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${SIZE}" height="${SIZE}"><ellipse cx="${left + w / 2}" cy="${cy}" rx="${rx}" ry="${ry}" fill="#000" fill-opacity="0.16"/></svg>`;
  return sharp(Buffer.from(svg)).blur(9).png().toBuffer();
}

async function fromCutout(file) {
  const target = Math.round(SIZE * FILL);
  const product = await sharp(file).resize(target, target, { fit: "inside" }).png().toBuffer();
  const { width: w, height: h } = await sharp(product).metadata();
  const left = Math.round((SIZE - w) / 2);
  const top = Math.round((SIZE - h) / 2);
  const layers = [];
  if (shadowOn) layers.push({ input: await shadowLayer(left, top, w, h), left: 0, top: 0 });
  layers.push({ input: product, left, top });
  return sharp({ create: { width: SIZE, height: SIZE, channels: 3, background: "#ffffff" } }).composite(layers).png().toBuffer();
}

async function fromRawTrim(src) {
  const trimmed = await sharp(src).rotate().flatten({ background: "#ffffff" }).trim({ background: "#ffffff", threshold: 18 }).toBuffer();
  const target = Math.round(SIZE * FILL);
  const product = await sharp(trimmed).resize(target, target, { fit: "inside" }).toBuffer();
  return sharp({ create: { width: SIZE, height: SIZE, channels: 3, background: "#ffffff" } }).composite([{ input: product, gravity: "centre" }]).png().toBuffer();
}

fs.mkdirSync(outDir, { recursive: true });
const summary = { processed: [], skipped: [], missing: [], oversize: [] };
for (const slug of slugs) {
  const rawName = rawBySlug.get(slug);
  if (!rawName) {
    summary.missing.push(slug);
    continue;
  }
  const dest = path.join(outDir, `${slug}.webp`);
  if (fs.existsSync(dest) && !force) {
    summary.skipped.push(slug);
    continue;
  }
  const cut = path.join(cutDir, `${slug}.png`);
  const useCut = fs.existsSync(cut) && !manifest.skipCutout.includes(slug);
  const canvas = useCut ? await fromCutout(cut) : await fromRawTrim(path.join(rawDir, rawName));
  const { out, q } = await encode(canvas);
  fs.writeFileSync(dest, out);
  summary.processed.push(`${slug}${useCut ? "" : " (trim path)"}`);
  if (out.length > MAX_BYTES) summary.oversize.push(`${slug} (${out.length} B at q${q})`);
}
const orphans = only.length ? [] : [...rawBySlug.keys()].filter((s) => !slugs.includes(s));
console.log(`processed: ${summary.processed.length}  skipped: ${summary.skipped.length}  missing: ${summary.missing.length}`);
if (summary.processed.length) console.log("  " + summary.processed.join(", "));
if (summary.missing.length) console.log("missing raw:", summary.missing.join(", "));
if (orphans.length) console.log("raw files matching no slug:", orphans.join(", "));
if (summary.oversize.length) console.log("still over 80 KB:", summary.oversize.join(", "));
