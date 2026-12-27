const { readFileSync, writeFileSync } = require("node:fs");
const { resolve } = require("node:path");
const { spawnSync } = require("node:child_process");

const root = resolve(__dirname, "../..");
if (!process.argv[2]) {
  console.error(
    "Usage: npm run build:firebase -- /path/to/public-firebase-defines.json",
  );
  process.exit(1);
}
const file = resolve(process.cwd(), process.argv[2]);
const defines = JSON.parse(readFileSync(file, "utf8"));
const project = defines.FIREBASE_PROJECT_ID;
const region = defines.FUNCTIONS_REGION ?? "europe-west1";
if (
  defines.USE_FIREBASE_EMULATORS !== false ||
  typeof project !== "string" ||
  !/^[a-z][a-z0-9-]{4,28}[a-z0-9]$/.test(project) ||
  project.startsWith("demo-") ||
  !["europe-west1", "me-west1"].includes(region) ||
  !["FIREBASE_API_KEY", "FIREBASE_APP_ID", "FIREBASE_SENDER_ID"].every(
    (key) => typeof defines[key] === "string" && defines[key].length > 0,
  )
) {
  console.error(
    "Supply a real project, public Web app configuration and USE_FIREBASE_EMULATORS=false.",
  );
  process.exit(1);
}
const output = `flutter_app/build/firebase/${project}`;
const result = spawnSync(
  "flutter",
  [
    "build",
    "web",
    "--release",
    "--web-content-hash",
    `--dart-define-from-file=${file}`,
    `--output=${resolve(root, output)}`,
  ],
  {
    cwd: resolve(root, "flutter_app"),
    stdio: "inherit",
  },
);
if (result.error || result.status !== 0) {
  console.error(
    "Firebase web build failed. No deployment configuration was generated.",
  );
  process.exit(result.status || 1);
}
const config = JSON.parse(readFileSync(resolve(root, "firebase.json"), "utf8"));
delete config.emulators;
config.hosting.public = output;
for (const rewrite of config.hosting.rewrites) {
  if (rewrite.function?.functionId === "api") rewrite.function.region = region;
}
writeFileSync(
  resolve(root, ".firebase-deploy.generated.json"),
  JSON.stringify(config, null, 2) + "\n",
);
console.log(`Built ${project} in ${output}.`);
console.log("Prepared .firebase-deploy.generated.json. Nothing was deployed.");
