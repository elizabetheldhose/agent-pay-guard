import imageVersions from "@/lib/image-versions.json";

/** slug -> short content hash of the processed WebP; written by tools/product-images/run.mjs. */
export type ImageVersions = Record<string, string>;

/**
 * Appends `?v=<hash>` to a `/products/<slug>.webp` URL when a hash is known, so a replaced photo
 * is refetched instead of served from a stale browser or optimizer cache. Other URLs pass through.
 */
export function versionedImageUrl(
  src: string,
  versions: ImageVersions = imageVersions,
): string {
  const match = /^\/products\/([a-z0-9-]+)\.webp$/.exec(src);
  const hash = match ? versions[match[1]] : undefined;
  return hash ? `${src}?v=${hash}` : src;
}
