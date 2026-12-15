// Emulator review identity only. Generates no measurements and never touches production.
const assert = require("node:assert/strict");
const { randomBytes } = require("node:crypto");
const { chmodSync, existsSync, mkdirSync, readFileSync, writeFileSync } = require("node:fs");
const { resolve } = require("node:path");
const { initializeApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
assert.equal(process.env.GCLOUD_PROJECT, "demo-aerovision");
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, "127.0.0.1:9099");
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8280");
initializeApp({ projectId: "demo-aerovision" });
const db = getFirestore();
const id = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const uid = "hardware-review-surfer";
const email = "hardware-review@example.test";
const destination = resolve(__dirname, "../../local_data/controller-review-account.json");
async function create(path, data) {
  const ref = db.doc(path);
  await db.runTransaction(async (tx) => {
    const old = await tx.get(ref);
    if (!old.exists) tx.create(ref, data);
    else for (const key of ["user_id", "group_id", "user_type", "head_coach_user_id"])
      if (key in data) assert.equal(old.get(key), data[key], `Reserved review identity conflict: ${path}`);
  });
}
async function main() {
  const saved = existsSync(destination) ? JSON.parse(readFileSync(destination, "utf8")) : null;
  let account;
  try { account = await getAuth().getUser(uid); }
  catch (error) { if (error.code !== "auth/user-not-found") throw error; }
  if (account) {
    assert.equal(account.email, email);
    assert.ok(saved, "Existing review account has no local credential file; refusing to reset it.");
  }
  const credentials = saved ?? { email, password: randomBytes(24).toString("base64url"), owner_id: id(901) };
  assert.equal(credentials.email, email);
  assert.equal(credentials.owner_id, id(901));
  if (!account) await getAuth().createUser({ uid, email, password: credentials.password, emailVerified: true });
  mkdirSync(resolve(__dirname, "../../local_data"), { recursive: true });
  writeFileSync(destination, JSON.stringify(credentials, null, 2), { mode: 0o600 });
  chmodSync(destination, 0o600);
  await create(`auth_identities/${uid}`, { user_id: id(901) });
  await create(`users/${id(901)}`, { user_id: id(901), user_type: "surfer", display_name: "Hardware review surfer" });
  assert.equal((await db.doc(`users/${id(1)}`).get()).get("user_type"), "coach", "Import the preserved demo review fixtures first.");
  await create(`groups/${id(911)}`, { group_id: id(911), group_name: "Hardware review — live sensor data", head_coach_user_id: id(1) });
  for (const n of [1, 6, 901]) await create(`relations/${id(911)}_${id(n)}`, {
    group_id: id(911), user_id: id(n), user_type: n === 901 ? "surfer" : "coach", membership_status: "approved",
    requested_at: Timestamp.now(), reviewed_at: Timestamp.now(), reviewed_by: id(1), revision: 1,
  });
  console.log("Hardware-review identity/group ready in demo-aerovision; private credentials saved outside Git. No telemetry generated.");
}
main().catch(() => { console.error("Hardware review setup failed; existing data was preserved."); process.exitCode = 1; }).finally(() => db.terminate());
