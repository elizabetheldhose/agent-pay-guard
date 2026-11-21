// Generates CREDITS.md from credits.csv. Rows without values are listed as "source not recorded".
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const lines = fs.readFileSync(path.join(here, "credits.csv"), "utf8").split(/\r?\n/).filter(Boolean).slice(1);
const known = [], unknown = [];
for (const line of lines) {
  const [slug, photographer = "", url = ""] = line.split(",").map((s) => s.trim());
  (photographer && url ? known : unknown).push({ slug, photographer, url });
}
let md = "# Image credits\n\nProduct photos in `frontend/public/products/` are processed copies of the photos below.\n\n## Credited\n\n";
md += known.length ? known.map((r) => `- \`${r.slug}\`: Photo by ${r.photographer} on [Unsplash](${r.url})`).join("\n") + "\n" : "_None recorded yet._\n";
md += "\n## Source not recorded\n\n";
md += unknown.length ? unknown.map((r) => `- \`${r.slug}\`: source not recorded`).join("\n") + "\n" : "_None._\n";
fs.writeFileSync(path.join(here, "CREDITS.md"), md);
console.log(`CREDITS.md: ${known.length} credited, ${unknown.length} source not recorded`);
