const { mkdirSync, copyFileSync } = require("node:fs");
const { resolve } = require("node:path");
const destination = resolve(__dirname, "../lib/contracts");
mkdirSync(destination, { recursive: true });
for (const name of [
  "dashboard.schema.json",
  "controller.schema.json",
  "metrics.json",
  "preferences.json",
  "layouts.json",
  "logs.json",
]) {
  copyFileSync(
    resolve(__dirname, "../../contracts", name),
    resolve(destination, name),
  );
}
