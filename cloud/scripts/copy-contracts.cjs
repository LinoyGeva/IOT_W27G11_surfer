const { mkdirSync, copyFileSync } = require("node:fs");
const { resolve } = require("node:path");
const destination = resolve(__dirname, "../lib/contracts");
mkdirSync(destination, { recursive: true });
copyFileSync(
  resolve(__dirname, "../../contracts/dashboard.schema.json"),
  resolve(destination, "dashboard.schema.json"),
);
