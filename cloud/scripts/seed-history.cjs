// Deterministic synthetic playback fixtures. Never connects real controller uploads.
const assert = require("node:assert/strict");
const { createHash } = require("node:crypto");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
assert.equal(process.env.GCLOUD_PROJECT, "demo-aerovision");
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, "127.0.0.1:9099");
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8280");
initializeApp({ projectId: "demo-aerovision" });
const db = getFirestore();
const id = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
function sampleId(key) {
  const hash = createHash("sha256").update(key).digest("hex");
  return `${hash.slice(0, 8)}-${hash.slice(8, 12)}-4${hash.slice(13, 16)}-8${hash.slice(17, 20)}-${hash.slice(20, 32)}`;
}
async function seed() {
  const writer = db.bulkWriter();
  let created = 0,
    preserved = 0;
  const writes = [];
  try {
    for (const n of [21, 22, 23, 24]) {
      const session = (await db.doc(`sessions/${id(n)}`).get()).data();
      assert.ok(
        session?.ended_at &&
          session.user_id === id(n === 23 ? 3 : n === 24 ? 4 : 2),
        "Run seed:demo first. Only synthetic recordings can be seeded.",
      );
      const from = session.started_at.toMillis(),
        to = session.ended_at.toMillis();
      assert.ok(
        to > from && to - from <= 7200000,
        "Synthetic recording must be at most two hours.",
      );
      for (
        let offset = 0, index = 0;
        offset <= to - from;
        offset += 10000, index++
      ) {
        if (index >= 12 && index <= 15) continue; // An explicit 50-second gap.
        for (const stream of ["atlas", "heart_rate", "motion"]) {
          const sample_id = sampleId(`${id(n)}:${stream}:${index}`);
          const data =
            stream === "atlas"
              ? {
                  sog_mps:
                    index === 8
                      ? null
                      : index === 0
                        ? 0
                        : 4 + Math.sin(index / 6 + n) * 2,
                  trim_raw_deg: Math.sin(index / 8) * 5,
                  heel_raw_deg: Math.cos(index / 9) * 12,
                  latitude: null,
                  longitude: null,
                  heading_deg: (index * 3) % 360,
                  cog_deg: null,
                }
              : stream === "heart_rate"
                ? {
                    bpm: index === 8 ? null : 100 + (index % 30),
                    contact_detected: null,
                    energy_expended_kj: null,
                    rr_intervals_ms: [],
                  }
                : {
                    acc: { x: Math.sin(index), y: 0, z: 9.81 },
                    gyro: null,
                    mag: null,
                    source_timestamp_ns: String(BigInt(index) * 10000000000n),
                    source_clock: "synthetic_monotonic",
                  };
          writes.push(
            writer
              .create(
                db.doc(`sessions/${id(n)}/${stream}_samples/${sample_id}`),
                {
                  sample_id,
                  session_id: id(n),
                  received_at: Timestamp.fromMillis(from + offset),
                  ...data,
                },
              )
              .then(() => {
                created++;
              })
              .catch((error) => {
                if (error.code !== 6) throw error;
                preserved++;
              }),
          );
        }
      }
    }
  } finally {
    await writer.close();
  }
  await Promise.all(writes);
  console.log(
    `Synthetic history ready: ${created} samples created, ${preserved} existing samples preserved.`,
  );
  console.log(
    "History: select the Noa, Amir and Dana morning recordings for common-overlap playback. Initial values include zero, an explicit null at +80 s and a gap from +120 to +150 s.",
  );
}
seed()
  .catch((error) => {
    console.error("Synthetic history setup failed:", error.message);
    process.exitCode = 1;
  })
  .finally(() => db.terminate());
