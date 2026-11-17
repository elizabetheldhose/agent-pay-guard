import path from "node:path";
import { defineConfig } from "vitest/config";

// Pure-logic tests run in node (the default). A component test opts in to the browser-like
// environment with a `// @vitest-environment jsdom` comment on its first line.
export default defineConfig({
  esbuild: { jsx: "automatic" },
  resolve: {
    alias: { "@": path.resolve(__dirname) },
  },
  test: {
    environment: "node",
    include: ["**/*.test.{ts,tsx}"],
    exclude: ["node_modules/**", ".next/**"],
  },
});
