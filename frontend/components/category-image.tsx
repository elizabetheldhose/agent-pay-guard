"use client";

import { ShoppingBasket } from "lucide-react";
import Image from "next/image";
import { useState } from "react";
import { categoryImageUrl } from "@/lib/product-image-url";

/**
 * Square image area at the top of a home page category tile: the composed category image (600x600 WebP,
 * white background), or the basket icon when the category has no image or the file fails to load.
 * The parent tile must have the group class so the fallback circle can react to hover.
 */
export function CategoryImage({ slug }: { slug: string }) {
  const src = categoryImageUrl(slug);
  const [failedSrc, setFailedSrc] = useState<string | null>(null);

  if (!src || failedSrc === src) {
    return (
      <span
        aria-hidden="true"
        className="flex aspect-square w-full items-center justify-center"
      >
        <span className="flex size-10 items-center justify-center rounded-full bg-lime-tint text-success transition-colors group-hover:bg-lime">
          <ShoppingBasket size={19} />
        </span>
      </span>
    );
  }

  return (
    <span className="relative block aspect-square w-full">
      <Image
        src={src}
        alt=""
        fill
        // Four tiles per row inside the max-w-md column: (448 - 32 padding - 24 gaps) / 4 = 98px.
        sizes="(min-width: 448px) 98px, calc((100vw - 56px) / 4)"
        onError={() => setFailedSrc(src)}
        className="object-contain"
      />
    </span>
  );
}
