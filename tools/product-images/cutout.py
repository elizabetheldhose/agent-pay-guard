"""Background removal: raw/<slug>.<ext> -> cutouts/<slug>.png (transparent, cropped to the product bounding box).
Also writes cutouts/report.json and prints suspicious cutouts.
Usage: .venv/Scripts/python cutout.py [--force] [slug ...]
"""
import json
import os
import sys
from pathlib import Path

here = Path(__file__).resolve().parent
# Keep model weights inside the project (gitignored) instead of the user profile.
os.environ.setdefault("U2NET_HOME", str(here / ".models"))

import numpy as np
from PIL import Image, ImageOps
from rembg import new_session, remove
from scipy import ndimage

MAX_SIDE = 1600
FRINGE_MAX = 6.0  # px; hint thresholds, not verdicts
RAW, OUT = here / "raw", here / "cutouts"
manifest = json.loads((here / "manifest.json").read_text())
args = sys.argv[1:]
force = "--force" in args
only = [a for a in args if not a.startswith("--")]
seed_path = (here / ".." / ".." / "backend" / "src" / "main" / "resources" / "seed" / "products.json").resolve()
seed = json.loads(seed_path.read_text(encoding="utf-8"))
slugs = [p["slug"] for p in seed if not only or p["slug"] in only]
raw = {p.stem: p for p in RAW.iterdir() if p.suffix.lower() in {".jpg", ".jpeg", ".png", ".webp", ".avif", ".tif", ".tiff"}}

OUT.mkdir(exist_ok=True)
report_path = OUT / "report.json"
report = json.loads(report_path.read_text()) if report_path.exists() else {}
sessions = {}
flags = []

for slug in slugs:
    if slug in manifest["skipCutout"]:
        print(f"skip (manifest): {slug}")
        continue
    if slug not in raw:
        print(f"missing raw: {slug}")
        continue
    dest = OUT / f"{slug}.png"
    if dest.exists() and not force and slug in report:
        print(f"skip (exists): {slug}")
        continue
    model = manifest["modelOverrides"].get(slug, manifest["model"])
    if model not in sessions:
        sessions[model] = new_session(model)
    img = ImageOps.exif_transpose(Image.open(raw[slug])).convert("RGB")
    orig_size = list(img.size)
    if max(img.size) > MAX_SIDE:  # cap before removal: faster, and keeps cutouts small
        img.thumbnail((MAX_SIDE, MAX_SIDE), Image.LANCZOS)
    cut = remove(img, session=sessions[model]).convert("RGBA")
    a = np.array(cut)[:, :, 3]
    solid = a > 128
    ys, xs = np.where(a > 10)
    if len(xs) == 0:
        flags.append((slug, "empty cutout"))
        continue
    box = (int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1)
    cut.crop(box).save(dest)

    area = solid.sum() / a.size
    bbox_fill = solid.sum() / ((box[2] - box[0]) * (box[3] - box[1]))
    # Soft-fringe width: how many semi-transparent pixels sit along each pixel of outline (avg px of blur).
    outline = solid & ~ndimage.binary_erosion(solid)
    semi_px = ((a > 10) & (a < 245)).sum()
    fringe = semi_px / max(outline.sum(), 1)
    labels, n = ndimage.label(solid)
    sizes = np.sort(np.bincount(labels.ravel())[1:])[::-1] if n else np.array([])
    big = int((sizes > solid.sum() * 0.05).sum())
    stray = bool(len(sizes) > 1 and 0.05 * solid.sum() < sizes[1] < 0.25 * sizes[0])
    report[slug] = dict(model=model, area=round(float(area), 3), bbox_fill=round(float(bbox_fill), 3),
                        fringe_px=round(float(fringe), 2), pieces=big, stray_piece=stray,
                        bbox=list(box), size=list(img.size), original_size=orig_size)

    why = []
    if area < 0.08:
        why.append(f"product area small ({area:.0%} of photo)")
    if area > 0.80:
        why.append(f"product area large ({area:.0%} of photo): background probably kept")
    if fringe > FRINGE_MAX:
        why.append(f"wide soft edge (about {fringe:.1f} px of semi-transparent fringe)")
    if stray:
        why.append("a smaller stray piece next to the main product")
    if bbox_fill < 0.25:
        why.append(f"sparse mask inside its bbox ({bbox_fill:.0%})")
    if why:
        flags.append((slug, "; ".join(why)))
    print(f"cutout: {slug} [{model}] area={area:.0%} fringe={fringe:.1f}px pieces={big}")

report_path.write_text(json.dumps(report, indent=1))
print("\nFLAGGED:" if flags else "\nno flags")
for s, w in flags:
    print(f"  {s}: {w}")
