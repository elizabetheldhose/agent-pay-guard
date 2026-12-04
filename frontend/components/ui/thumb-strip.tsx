import { ProductImage } from "@/components/product-image";

export interface Thumb {
  key: string;
  src: string | null;
  name: string;
}

/** A row of small product thumbnails: at most `max`, then a "+N" pill for the rest. */
export function ThumbStrip({
  thumbs,
  total,
  max,
  size = 48,
}: {
  thumbs: Thumb[];
  /** How many items there are in all (may exceed `thumbs.length`). */
  total: number;
  max: number;
  size?: number;
}) {
  const shown = thumbs.slice(0, max);
  const more = total - shown.length;
  const box = { width: size, height: size };
  return (
    <ul className="flex items-center gap-2" aria-label="Item pictures">
      {shown.map((thumb) => (
        <li
          key={thumb.key}
          style={box}
          className="relative shrink-0 overflow-hidden rounded-xl border border-line bg-white"
        >
          <ProductImage src={thumb.src} alt="" sizes={`${size}px`} iconSize={16} />
        </li>
      ))}
      {more > 0 && (
        <li
          style={box}
          className="flex shrink-0 items-center justify-center rounded-xl bg-lime-tint text-xs font-bold text-ink"
        >
          +{more}
          <span className="sr-only"> more items</span>
        </li>
      )}
    </ul>
  );
}
