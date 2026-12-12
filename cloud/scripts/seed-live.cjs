// Explicit synthetic producer for local review. Never used by the website or Pi.
const assert = require("node:assert/strict");
const { createHash } = require("node:crypto");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
assert.equal(process.env.GCLOUD_PROJECT, "demo-aerovision");
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8280");
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, "127.0.0.1:9099");
const args = process.argv.slice(2);
assert.ok(args.length === 0 || (args.length === 2 && args[0] === "--seconds"));
const seconds = args.length ? Number(args[1]) : 0;
assert.ok(Number.isInteger(seconds) && seconds >= 0 && seconds <= 3600);
initializeApp({ projectId: "demo-aerovision" });
const db = getFirestore();
const id = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const sessions = [25, 26, 27, 28].map(id);
let stopped = false;
process.on("SIGINT", () => {
  stopped = true;
});
process.on("SIGTERM", () => {
  stopped = true;
});
function sampleId(session, stream, millis) {
  const hash = createHash("sha256")
    .update(`${session}/${stream}/${millis}`)
    .digest("hex");
  return `${hash.slice(0, 8)}-${hash.slice(8, 12)}-4${hash.slice(13, 16)}-8${hash.slice(17, 20)}-${hash.slice(20, 32)}`;
}
function fixture(session, stream, millis, slot) {
  const step = Math.floor(millis / 1000),
    wave = Math.sin(step / 7 + slot);
  const base = {
    session_id: session,
    sample_id: sampleId(session, stream, millis),
    received_at: Timestamp.fromMillis(millis),
  };
  if (stream === "atlas")
    return {
      ...base,
      sog_mps: step % 25 === 0 ? 0 : step % 37 === 0 ? null : 4 + slot + wave,
      heel_raw_deg: wave * 190,
      trim_raw_deg: wave * 5,
      latitude: null,
      longitude: null,
      heading_deg: step % 360,
      cog_deg: (step + 10) % 360,
    };
  if (stream === "heart_rate")
    return {
      ...base,
      bpm: 90 + slot * 10 + Math.round(wave * 15),
      contact_detected: true,
      energy_expended_kj: null,
      rr_intervals_ms: [600.5, 610.25],
    };
  return {
    ...base,
    acc: { x: wave, y: 0, z: 9.81 },
    gyro: step % 3 === 0 ? null : { x: 0, y: wave, z: 0 },
    mag: null,
    source_timestamp_ns: String(BigInt(millis) * 1000000n),
    source_clock: "synthetic-review-clock",
  };
}
async function upload(millis) {
  const batch = db.batch();
  for (let slot = 0; slot < sessions.length; slot++) {
    const session = sessions[slot];
    // Preserve one disconnected stream for independent freshness review.
    for (const stream of ["atlas", "heart_rate", "motion"]) {
      if (slot === 1 && stream === "heart_rate") continue;
      const value = fixture(session, stream, millis, slot);
      batch.set(
        db.doc(`sessions/${session}/${stream}_samples/${value.sample_id}`),
        value,
      );
    }
    batch.update(db.doc(`sessions/${session}`), {
      last_received_at: Timestamp.now(),
    });
  }
  await batch.commit();
}
async function seed() {
  const rows = await db.getAll(
    ...sessions.map((session) => db.doc(`sessions/${session}`)),
  );
  assert.ok(
    rows.every(
      (row) =>
        row.exists && String(row.get("display_name")).startsWith("Synthetic"),
    ),
    "Run seed:demo first; this producer accepts synthetic sessions only.",
  );
  assert.ok(
    rows.every((row) => row.get("ended_at") === null),
    "Keep ended fixtures unchanged.",
  );
  const start = Math.floor(Date.now() / 1000) * 1000;
  console.log(
    "Creating five minutes of SYNTHETIC samples for four local surfers.",
  );
  // Batched bounded fixture writes, using stable IDs for repeatable retries.
  for (let offset = -299; offset <= 0; offset++) {
    if (stopped) return;
    await upload(start + offset * 1000);
  }
  console.log(
    "Synthetic window ready. Open Live, select four surfers and Open view.",
  );
  for (let n = 0; n < seconds && !stopped; n++) {
    await new Promise((resolve) => setTimeout(resolve, 1000));
    if (!stopped) await upload(Math.floor(Date.now() / 1000) * 1000);
  }
  console.log(
    "Synthetic producer stopped; recordings stay open and stream ages continue increasing.",
  );
}
seed()
  .catch(() => {
    console.error(
      "Synthetic producer refused setup or could not reach the local emulators.",
    );
    process.exitCode = 1;
  })
  .finally(() => db.terminate());
