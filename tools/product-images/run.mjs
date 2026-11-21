// Full pipeline: cutouts (Python/rembg) then compose (sharp).
// Usage: node run.mjs [--force] [--no-shadow] [slug ...]
import { spawnSync } from "node:child_process";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const args = process.argv.slice(2);
const py = path.join(here, ".venv", process.platform === "win32" ? "Scripts/python.exe" : "bin/python");
const run = (cmd, a) => {
  const r = spawnSync(cmd, a, { cwd: here, stdio: "inherit" });
  if (r.status) process.exit(r.status);
};
run(py, ["cutout.py", ...args.filter((a) => a !== "--no-shadow")]);
run(process.execPath, ["process.mjs", ...args]);
