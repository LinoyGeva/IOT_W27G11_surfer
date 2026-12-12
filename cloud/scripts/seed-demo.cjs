// Synthetic review fixtures only. No telemetry generation or production writes.
const assert = require("node:assert/strict");
const { initializeApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
const { provisionAdmin } = require("../lib/provision-admin");

assert.equal(process.env.GCLOUD_PROJECT, "demo-aerovision");
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, "127.0.0.1:9099");
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8280");
initializeApp({ projectId: "demo-aerovision" });
const auth = getAuth();
const db = getFirestore();
const id = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const password = "Synthetic-review-123!";
const now = Date.now();
const time = (offset) => Timestamp.fromMillis(now + offset);
async function create(path, data) {
  try {
    await db.doc(path).create(data);
  } catch (failure) {
    if (failure.code !== 6) throw failure;
  }
}
async function seed() {
  const profiles = [
    [1, "coach", "Synthetic Coach", "coach"],
    [2, "surfer", "Synthetic Noa", "noa"],
    [3, "surfer", "Synthetic Amir", "amir"],
    [4, "surfer", "Synthetic Dana", "dana"],
    [5, "surfer", "Synthetic Eli", "eli"],
    [6, "coach", "Synthetic Admin", "admin"],
  ];
  for (const [n, role, name, slug] of profiles) {
    const uid = `synthetic-review-${slug}`;
    try {
      await auth.getUser(uid);
    } catch (failure) {
      if (failure.code !== "auth/user-not-found") throw failure;
      await auth.createUser({
        uid,
        email: `${slug}@example.test`,
        password,
        emailVerified: true,
        displayName: name,
      });
    }
    await create(`auth_identities/${uid}`, { user_id: id(n) });
    await create(`users/${id(n)}`, {
      user_id: id(n),
      display_name: name,
      user_type: role,
    });
  }
  if ((await db.doc(`users/${id(6)}`).get()).get("user_type") !== "admin") {
    await provisionAdmin(
      "demo-aerovision",
      "synthetic-review-admin",
      "Synthetic Admin",
    );
  }
  for (const [g, name, members] of [
    [11, "Synthetic — North training", [1, 2, 3, 5, 6]],
    [12, "Synthetic — South training", [1, 2, 4, 6]],
  ]) {
    await create(`groups/${id(g)}`, {
      group_id: id(g),
      group_name: name,
      head_coach_user_id: id(1),
    });
    for (const n of members) {
      await create(`relations/${id(g)}_${id(n)}`, {
        user_id: id(n),
        group_id: id(g),
        user_type: n === 1 || n === 6 ? "coach" : "surfer",
        membership_status: "approved",
        requested_at: time(-86400000),
        reviewed_at: time(-86400000),
        reviewed_by: id(1),
        revision: 1,
      });
      if (n === 6)
        await db
          .doc(`relations/${id(g)}_${id(n)}`)
          .set({ user_type: "coach" }, { merge: true });
    }
  }
  const fixtures = [
    [21, 2, "Synthetic — Noa morning training", -86400000, -82800000, [11]],
    [22, 2, "Synthetic — Noa private practice", -172800000, -169200000, []],
    [23, 3, "Synthetic — Amir morning training", -85800000, -82200000, [11]],
    [24, 4, "Synthetic — Dana morning training", -85200000, -81600000, [12]],
    [25, 2, "Synthetic — Noa open recording", -3600000, null, []],
    [26, 3, "Synthetic — Amir offline recording", -1800000, null, []],
    [27, 4, "Synthetic — Dana open recording", -1800000, null, []],
    [28, 5, "Synthetic — Eli open recording", -1800000, null, []],
  ];
  for (const [n, owner, name, start, end, sharing] of fixtures) {
    const path = `sessions/${id(n)}`;
    // One transaction: retries never overwrite edited names or sharing lists.
    await db.runTransaction(async (tx) => {
      if ((await tx.get(db.doc(path))).exists) return;
      tx.create(db.doc(path), {
        session_id: id(n),
        user_id: id(owner),
        display_name: name,
        started_at: time(start),
        ended_at: end === null ? null : time(end),
        last_received_at: n === 26 ? time(-600000) : null,
        sharing_revision: 0,
      });
      for (const g of sharing)
        tx.create(db.doc(`${path}/group_access/${id(g)}`), { group_id: id(g) });
    });
  }
  console.log("Synthetic review fixtures ready at http://127.0.0.1:5050");
  console.log(
    "Accounts: coach@example.test, noa@example.test, amir@example.test, dana@example.test, eli@example.test, admin@example.test",
  );
  console.log(`Local-only password: ${password}`);
  console.log(
    "Existing fixtures and owner edits were preserved. No samples or real uploads were created.",
  );
}
seed()
  .catch(() => {
    console.error(
      "Synthetic fixture setup failed. Check the emulator hosts and retry.",
    );
    process.exitCode = 1;
  })
  .finally(() => db.terminate());
