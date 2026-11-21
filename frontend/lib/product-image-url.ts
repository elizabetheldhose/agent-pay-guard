import imageVersions from "@/lib/image-versions.json";

/**
 * Content hashes of the processed WebPs, written by tools/product-images/run.mjs. Product images are keyed
 * by their bare slug, category images by "categories/<slug>".
 */
export type ImageVersions = Record<string, string>;

/**
 * Appends `?v=<hash>` to a `/products/<slug>.webp` or `/categories/<slug>.webp` URL when a hash is known, so
 * a replaced image is refetched instead of served from a stale browser or optimizer cache. Other URLs pass through.
 */
export function versionedImageUrl(
  src: string,
  versions: ImageVersions = imageVersions,
): string {
  const match = /^\/(products|categories)\/([a-z0-9-]+)\.webp$/.exec(src);
  if (!match) return src;
  const key = match[1] === "products" ? match[2] : `categories/${match[2]}`;
  const hash = versions[key];
  return hash ? `${src}?v=${hash}` : src;
}

/**
 * URL of a category's image, or null when it has none (no hash recorded), so the caller can show the
 * fallback icon without requesting a file that does not exist.
 */
export function categoryImageUrl(
  slug: string,
  versions: ImageVersions = imageVersions,
): string | null {
  if (!versions[`categories/${slug}`]) return null;
  return versionedImageUrl(`/categories/${slug}.webp`, versions);
}
