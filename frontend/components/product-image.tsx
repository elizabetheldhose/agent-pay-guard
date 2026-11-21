"use client";

import { ImageOff } from "lucide-react";
import Image from "next/image";
import { useState } from "react";
import { versionedImageUrl } from "@/lib/product-image-url";

/**
 * Store image (800x800 WebP, white background) or a neutral placeholder tile when the product
 * has no image or the file fails to load. Fill the nearest positioned parent.
 */
export function ProductImage({
  src,
  alt,
  sizes,
  preload = false,
  iconSize = 28,
}: {
  src: string | null;
  alt: string;
  sizes: string;
  preload?: boolean;
  iconSize?: number;
}) {
  const [failedSrc, setFailedSrc] = useState<string | null>(null);

  if (!src || failedSrc === src) {
    return (
      <span
        role={alt ? "img" : undefined}
        aria-label={alt || undefined}
        aria-hidden={alt ? undefined : true}
        className="absolute inset-0 flex items-center justify-center bg-neutral-100 text-neutral-300"
      >
        <ImageOff size={iconSize} strokeWidth={1.5} aria-hidden="true" />
      </span>
    );
  }

  return (
    <Image
      src={versionedImageUrl(src)}
      alt={alt}
      width={800}
      height={800}
      sizes={sizes}
      preload={preload}
      onError={() => setFailedSrc(src)}
      className="absolute inset-0 h-full w-full object-contain"
    />
  );
}
