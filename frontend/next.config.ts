import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  // Keep the investigator's token-by-token text/event-stream responses uncompressed.
  compress: false,
  cacheComponents: true,
  partialPrefetching: true,
  images: {
    // Only product and category images are optimized. `search` is left open on purpose: the cache-busting
    // hash (?v=<hash>, see lib/product-image-url.ts) changes whenever an image is reprocessed.
    localPatterns: [
      { pathname: "/products/**" },
      { pathname: "/categories/**" },
    ],
  },
  turbopack: {
    rules: {
      "*.css": {
        loaders: ["@tailwindcss/turbopack"],
        as: "*.css",
      },
    },
  },
  async rewrites() {
    const backendUrl = (
      process.env.BACKEND_URL ?? "http://localhost:8080"
    ).replace(/\/+$/, "");
    return [
      {
        source: "/api/:path*",
        destination: `${backendUrl}/api/:path*`,
      },
    ];
  },
};

export default nextConfig;
