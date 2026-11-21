// Full pipeline: cutouts (Python/rembg) then compose (sharp).
// Usage: node run.mjs [--force] [--no-shadow] [--versions-only] [slug ...]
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
// slug -> short content hash of each processed WebP, used by the frontend for cache-busting (?v=<hash>).
function writeVersions() {
  const dir = path.join(here, "..", "..", "frontend", "public", "products");
  const versions = {};
  for (const f of fs.readdirSync(dir).filter((n) => n.endsWith(".webp")).sort()) {
    versions[f.slice(0, -5)] = crypto.createHash("sha1").update(fs.readFileSync(path.join(dir, f))).digest("hex").slice(0, 8);
  }
  const file = path.join(here, "..", "..", "frontend", "lib", "image-versions.json");
  fs.writeFileSync(file, JSON.stringify(versions, null, 2) + "\n");
  console.log(`image-versions.json: ${Object.keys(versions).length} hashes`);
}

// --versions-only regenerates the hashes without running the pipeline.
if (!args.includes("--versions-only")) {
  run(py, ["cutout.py", ...args.filter((a) => a !== "--no-shadow")]);
  run(process.execPath, ["process.mjs", ...args]);
}
writeVersions();
