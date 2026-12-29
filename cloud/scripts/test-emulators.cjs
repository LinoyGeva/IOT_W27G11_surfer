const {
  readFileSync,
  writeFileSync,
  unlinkSync,
  existsSync,
  chmodSync,
  statSync,
} = require("node:fs");
const { generateKeyPairSync } = require("node:crypto");
const { resolve } = require("node:path");
const { spawnSync } = require("node:child_process");

const root = resolve(__dirname, "../..");
const config = JSON.parse(readFileSync(resolve(root, "firebase.json"), "utf8"));
// Reuse the real rules, indexes, function sources and Hosting rewrites. Only
// project/ports differ, so tests never clear interactive demo accounts.
config.emulators = {
  auth: { host: "127.0.0.1", port: 9199 },
  firestore: { host: "127.0.0.1", port: 8180, websocketPort: 9250 },
  functions: { host: "127.0.0.1", port: 5101 },
  hosting: { host: "127.0.0.1", port: 5150 },
  hub: { host: "127.0.0.1", port: 4401 },
  logging: { host: "127.0.0.1", port: 4501 },
  eventarc: { host: "127.0.0.1", port: 9300 },
  tasks: { host: "127.0.0.1", port: 9500 },
  ui: { enabled: false },
  singleProjectMode: true,
};
const generated = resolve(root, ".firebase-test.generated.json");
const controller = process.argv.includes("--controller");
writeFileSync(generated, JSON.stringify(config, null, 2));
const secretFile = resolve(root, "cloud/.secret.local");
const previousSecret = existsSync(secretFile)
  ? { bytes: readFileSync(secretFile), mode: statSync(secretFile).mode & 0o777 }
  : null;
const signing = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
const secret = signing.privateKey.export({ type: "pkcs8", format: "pem" });
writeFileSync(
  secretFile,
  `HUB_SIGNING_KEY_B64=${Buffer.from(secret).toString("base64")}\n`,
  { mode: 0o600 },
);
chmodSync(secretFile, 0o600);
try {
  const result = spawnSync(
    process.execPath,
    [
      require.resolve("firebase-tools/lib/bin/firebase.js"),
      "emulators:exec",
      "--project",
      "demo-aerovision-test",
      "--config",
      generated,
      "--only",
      "auth,firestore,functions,hosting",
      controller
        ? "node scripts/controller-emulator-test.cjs"
        : "node --test --test-concurrency=1 tests/*.test.cjs",
    ],
    {
      stdio: "inherit",
      cwd: resolve(__dirname, ".."),
      env: {
        ...process.env,
        HUB_TEST_SIGNING_PUBLIC: signing.publicKey
          .export({ type: "spki", format: "pem" })
          .toString(),
      },
    },
  );
  process.exitCode = result.status ?? 1;
} finally {
  unlinkSync(generated);
  if (previousSecret) {
    writeFileSync(secretFile, previousSecret.bytes);
    chmodSync(secretFile, previousSecret.mode);
  } else unlinkSync(secretFile);
}
