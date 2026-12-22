import { defineConfig } from "tsup";

export default defineConfig({
  entry: {
    index: "src/index.ts",
    "core/index": "src/core/index.ts",
    "schemas/index": "src/schemas/index.ts",
    "sa/index": "src/sa/index.ts",
    "server/index": "src/server/index.ts",
    "intents/index": "src/intents/index.ts",
  },
  format: ["esm"],
  dts: { resolve: true },
  sourcemap: true,
  target: "es2022",
  clean: true,
});
