# Product images

Turns raw photos in `raw/<slug>.<ext>` into 800x800 WebP store images in `frontend/public/products/<slug>.webp`
(pure white background, product about 70% of the frame, under 80 KB). `raw/`, `cutouts/`, `.venv/`, `.models/` and
`contact-sheet.webp` are gitignored and must never be committed.

## Pipeline

1. `cutout.py` removes the background with rembg and writes a transparent PNG (long side capped at 1600 px,
   cropped to the product) to `cutouts/<slug>.png`, plus `cutouts/report.json` with the numbers behind the flags.
2. `process.mjs` crops, centres the product on a white canvas, adds one fixed soft shadow, and encodes WebP.
   Slugs listed in `manifest.json` under `skipCutout` use the older border-trim path on the raw photo instead.
3. `categories.mjs` composes one 600x600 image per home page category into `frontend/public/categories/<slug>.webp`
   (under 60 KB): two cutouts on pure white, the more popular one larger in front and the second raised behind it, the
   same soft shadow as products. The pair is scaled so its longer side is 85% of the canvas and its bounding box is
   centred, identically for every category. `run.mjs` always rebuilds all of them (`--categories-only` skips the
   product steps). No database change: the frontend builds the path from the category slug.
4. `contact-sheet.mjs [--originals] [--categories]` renders every result into `contact-sheet.webp` for review; each
   category is shown large and at real tile size (98 px, 1x and 2x).

```
python -m venv .venv                         # once
.venv/Scripts/python -m pip install -r requirements.txt
npm install                                  # sharp
node run.mjs --force                         # all products
node run.mjs --force filter-coffee           # only some slugs
node process.mjs --force --no-shadow         # recompose without the shadow
node contact-sheet.mjs --originals           # review sheet
```

`run.mjs` also rewrites `frontend/lib/image-versions.json` (slug -> short content hash of each processed WebP) on every
run. `ProductImage` appends `?v=<hash>` to `/products/...` URLs, so a replaced photo is refetched instead of served from a
stale cache. `node run.mjs --versions-only` regenerates the hashes without reprocessing, and the file is committed.

`manifest.json`: `model` (default `birefnet-general-lite`), `modelOverrides` (per slug), `shadow`, `skipCutout`,
`categoryProducts` (category slug -> [front, back] product slugs; default is the 2 most popular products with a cutout)
and `categoryFallback` (category slugs intentionally left on the basket icon; `lib/category-images.test.ts` requires every
seed category to have an image or be listed here). Category hashes in `image-versions.json` are keyed `categories/<slug>`.

## Flags are hints

`cutout.py` lists cutouts that look suspicious: product area very small or very large, a wide soft edge, a smaller
stray piece, or a sparse mask. These are hints, not verdicts: they miss things like a hand or jug left attached to
a cup, and they fire on photos where the product is simply small in the frame. Always check the contact sheet.

## Model and licence

The model is BiRefNet (`birefnet-general-lite`), MIT-licensed
([code](https://github.com/ZhengPeng7/BiRefNet), [model card](https://huggingface.co/ZhengPeng7/BiRefNet_lite)),
used through rembg (MIT) and downloaded by rembg as an ONNX conversion (about 224 MB) from rembg's GitHub release page
into `.models/`.

**Caveat:** the converted ONNX file that rembg hosts has no separate licence statement. We rely on the MIT licence
of the original BiRefNet project. Do not use BRIA models (non-commercial) and do not use `isnet-general-use`:
its repository licenses code under Apache-2.0 but states no licence for the pretrained weights.

## Credits

`credits.csv` holds `slug,photographer,unsplash_url`. Fill in the rows you know, then run `node make-credits.mjs` to
regenerate `CREDITS.md`. Rows without values are listed as "source not recorded"; never guess names.
