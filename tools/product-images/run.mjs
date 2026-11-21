// Full pipeline: cutouts (Python/rembg), compose products (sharp), compose category images (sharp).
// Usage: node run.mjs [--force] [--no-shadow] [--versions-only] [--categories-only] [slug ...]
import { spawnSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const args = process.argv.slice(2);
const py = path.join(here, ".venv", process.platform === "win32" ? "Scripts/python.exe" : "bin/python");
const run = (cmd, a) => {
  const r = spawnSync(cmd, a, { cwd: here, stdio: "inherit" });
  if (r.status) process.exit(r.status);
};
const publicDir = path.join(here, "..", "..", "frontend", "public");
const hash = (file) => crypto.createHash("sha1").update(fs.readFileSync(file)).digest("hex").slice(0, 8);
const webps = (dir) => (fs.existsSync(dir) ? fs.readdirSync(dir).filter((n) => n.endsWith(".webp")).sort() : []);

// Content hash of each processed WebP, used by the frontend for cache-busting (?v=<hash>).
// Product keys are the bare slug; category images use "categories/<slug>".
function writeVersions() {
  const versions = {};
  const products = path.join(publicDir, "products");
  const categories = path.join(publicDir, "categories");
  const entries = [
    ...webps(products).map((f) => [f.slice(0, -5), path.join(products, f)]),
    ...webps(categories).map((f) => [`categories/${f.slice(0, -5)}`, path.join(categories, f)]),
  ];
  for (const [key, file] of entries.sort(([a], [b]) => a.localeCompare(b))) versions[key] = hash(file);
  const file = path.join(here, "..", "..", "frontend", "lib", "image-versions.json");
  fs.writeFileSync(file, JSON.stringify(versions, null, 2) + "\n");
  console.log(`image-versions.json: ${Object.keys(versions).length} hashes`);
}

// --versions-only regenerates the hashes; --categories-only skips the product steps.
if (!args.includes("--versions-only") && !args.includes("--categories-only")) {
  run(py, ["cutout.py", ...args.filter((a) => a !== "--no-shadow" && a !== "--categories-only")]);
  run(process.execPath, ["process.mjs", ...args]);
}
if (!args.includes("--versions-only")) {
  // Cheap and deterministic, so all 8 are always rebuilt (picks can depend on any product).
  run(process.execPath, ["categories.mjs"]);
}
writeVersions();
