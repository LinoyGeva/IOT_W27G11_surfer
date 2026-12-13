// Synthetic diagnostics only. Refuses production projects and real uploads.
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
assert.equal(process.env.GCLOUD_PROJECT, "demo-aerovision");
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8280");
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, "127.0.0.1:9099");
initializeApp({ projectId: "demo-aerovision" });
const db = getFirestore(),
  { acceptLog } = require("../lib/logs");
const id = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const levels = ["DEBUG", "INFO", "WARN", "ERROR", "UNKNOWN"];
function input(log_id, index, at) {
  return {
    log_id,
    session_id: index % 4 === 0 ? null : id(21),
    occurred_at: new Date(at).toISOString(),
    producer_id: "synthetic-pi-review",
    component:
      index % 13 === 0
        ? "FUTURE_SENSOR"
        : ["HUB", "GARMIN_HRM", "VAKAROS_ATLAS", "MAVERICK", "CLOUD_UPLOAD"][
            index % 5
          ],
    level: index % 13 === 0 ? "TRACE" : levels[index % 5],
    event_code: index % 11 === 10 ? "SYNTHETIC_BUFFERED" : "SYNTHETIC_STATUS",
    message: `Synthetic diagnostic ${index}${index % 11 === 10 ? " — delayed buffered error" : ""}`,
    context: { input_mode: "synthetic", sample_index: index },
    stack_trace:
      index % 11 === 10
        ? "Synthetic stack trace\n  at bufferedUpload (synthetic)"
        : null,
  };
}
async function main() {
  const seconds = process.argv.includes("--seconds")
    ? Number(process.argv[process.argv.indexOf("--seconds") + 1])
    : 0;
  assert.ok(
    Number.isInteger(seconds) && seconds >= 0 && seconds <= 900,
    "Choose 0–900 seconds.",
  );
  const existing = await db.doc(`system_logs/${id(600)}`).get(),
    baseline = existing.exists
      ? existing.get("occurred_at").toMillis()
      : Date.now() - 600000;
  for (let i = 0; i < 200; i++)
    await acceptLog(
      input(id(600 + i), i, baseline + (i % 11 === 10 ? -86400000 : i * 1000)),
    );
  console.log(
    "200 synthetic logs ready: all levels, unknown enums, buffered occurrences, and logs without sessions. Identical retries preserve upload times.",
  );
  const until = Date.now() + seconds * 1000;
  let index = 200;
  while (Date.now() < until) {
    await acceptLog(
      input(
        randomUUID(),
        index,
        Date.now() - (index % 11 === 10 ? 3600000 : 0),
      ),
    );
    index++;
    await new Promise((resolve) => setTimeout(resolve, 1000));
  }
  if (seconds)
    console.log(`Synthetic follow completed: ${index - 200} additional logs.`);
}
main()
  .catch((error) => {
    console.error("Synthetic log setup failed:", error.message);
    process.exitCode = 1;
  })
  .finally(() => db.terminate());
