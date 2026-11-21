// Shared by process.mjs (product images) and categories.mjs (category composites).
import sharp from "sharp";

// Encodes to WebP, stepping quality down until the file fits maxBytes.
export async function encode(buf, maxBytes) {
  let q = 88;
  let out;
  for (; q >= 40; q -= 6) {
    out = await sharp(buf).webp({ quality: q, effort: 6 }).toBuffer();
    if (out.length <= maxBytes) break;
  }
  return { out, q };
}

// The same soft contact shadow for every image: a blurred ellipse under the product's base.
export async function shadowLayer(size, left, top, w, h) {
  const rx = w * 0.34;
  const ry = Math.max(6, w * 0.035);
  const cy = Math.min(size - ry - 12, top + h - ry * 0.3);
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}"><ellipse cx="${left + w / 2}" cy="${cy}" rx="${rx}" ry="${ry}" fill="#000" fill-opacity="0.16"/></svg>`;
  return sharp(Buffer.from(svg)).blur(9).png().toBuffer();
}
