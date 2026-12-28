// Synthetic emulator identities/keys only. No production project or hardware.
const { test, beforeEach, after } = require("node:test");
const assert = require("node:assert/strict");
const {
  generateKeyPairSync,
  randomUUID,
  sign,
  verify,
  createHash,
} = require("node:crypto");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore } = require("firebase-admin/firestore");
const project = "demo-aerovision-test";
assert.equal(process.env.GCLOUD_PROJECT, project);
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8180");
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, "127.0.0.1:9199");
const app = initializeApp({ projectId: project }, "device-account-tests");
const auth = getAuth(app),
  db = getFirestore(app);
const base = `http://127.0.0.1:5101/${project}/europe-west1/api/api/v1`;
const testDevices = new Map();
async function api(account, method, path, body, status = 200) {
  const response = await fetch(base + path, {
    method,
    headers: {
      ...(account
        ? {
            Authorization: `Bearer ${typeof account.token === "function" ? account.token(method, path, body) : account.token}`,
          }
        : {}),
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const value = await response.json();
  assert.equal(
    response.status,
    status,
    `${method} ${path}: ${JSON.stringify(value)}`,
  );
  return value;
}
async function account(role = "surfer", verified = true) {
  const email = `synthetic-${randomUUID()}@example.test`;
  const response = await fetch(
    `http://127.0.0.1:9199/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo-key`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        email,
        password: "Synthetic-only-password-123!",
        returnSecureToken: true,
      }),
    },
  );
  const saved = await response.json();
  await auth.updateUser(saved.localId, { emailVerified: verified });
  const value = { uid: saved.localId, email, token: saved.idToken };
  value.user = await api(value, "POST", "/registration", {
    display_name: `Synthetic ${role}`,
    user_type: role,
  });
  return value;
}
function device() {
  const keys = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
  const id = randomUUID();
  let setupSequence = 0;
  function signed(value) {
    const bytes = Buffer.from(JSON.stringify(value));
    return {
      payload: bytes.toString("base64url"),
      signature: sign("sha256", bytes, keys.privateKey).toString("base64url"),
    };
  }
  const pi = {
    id,
    signed,
    signUpload: (bytes) =>
      sign("sha256", bytes, keys.privateKey).toString("base64url"),
    challenge: (target, previous = null, sequence = 0, state = "IDLE") => ({
      ...signed({
        version: 1,
        project_id: project,
        device_id: id,
        nonce: randomUUID(),
        target_user_id: target.user.user_id,
        current_user_id: previous?.user_id ?? null,
        active_grant_id: previous?.grant_id ?? null,
        last_sequence: sequence,
        setup_sequence: ++setupSequence,
        session_state: state,
      }),
      public_key: keys.publicKey
        .export({ type: "spki", format: "der" })
        .toString("base64url"),
    }),
  };
  testDevices.set(id, pi);
  return pi;
}
function claims(response) {
  const envelope = response.grant;
  assert.equal(
    verify(
      "sha256",
      Buffer.from(envelope.payload, "base64url"),
      process.env.HUB_TEST_SIGNING_PUBLIC,
      Buffer.from(envelope.signature, "base64url"),
    ),
    true,
  );
  const value = JSON.parse(
    Buffer.from(envelope.payload, "base64url").toString(),
  );
  assert.equal(value.project_id, project);
  assert.match(value.upload_token, /^[A-Za-z0-9_-]{43}$/);
  assert.equal("refresh_token" in value, false);
  assert.equal("id_token" in value, false);
  return value;
}
function proof(pi, grant) {
  return pi.signed({
    version: 1,
    project_id: project,
    device_id: pi.id,
    grant_id: grant.grant_id,
    nonce: grant.nonce,
  });
}
const credential = (grant, sequence, sessionId) => ({
  token: (method, path, body) => {
    const digest = createHash("sha256")
      .update(body === undefined ? "" : JSON.stringify(body))
      .digest("hex");
    const message = [
      "aerovision-upload-v1",
      grant.grant_id,
      String(sequence),
      sessionId,
      method,
      path,
      digest,
    ].join("\n");
    return `avhub.${grant.grant_id}.${sequence}.${sessionId}.${grant.upload_token}.${testDevices.get(grant.device_id).signUpload(Buffer.from(message))}`;
  },
});
const start = (id) => ({
  contract_version: 1,
  session_id: id,
  started_at: "2026-12-27T08:00:00Z",
});
const end = (id) => ({
  contract_version: 1,
  session_id: id,
  ended_at: "2026-12-27T08:01:00Z",
  reason: "user_stop",
});
beforeEach(async () => {
  await fetch(
    `http://127.0.0.1:8180/emulator/v1/projects/${project}/databases/(default)/documents`,
    { method: "DELETE" },
  );
  await fetch(
    `http://127.0.0.1:9199/emulator/v1/projects/${project}/accounts`,
    { method: "DELETE" },
  );
});
after(() => deleteApp(app));

test("device authorization is authenticated, Pi-bound, idempotent and unusable for dashboard data", async () => {
  const owner = await account(),
    unverified = await account("surfer", false),
    other = await account();
  const pi = device(),
    challenge = pi.challenge(owner);
  await api(null, "POST", "/controller/handoffs", challenge, 401);
  await api(
    unverified,
    "POST",
    "/controller/handoffs",
    pi.challenge(unverified),
    403,
  );
  await api(other, "POST", "/controller/handoffs", challenge, 403);
  await api(
    owner,
    "POST",
    "/controller/handoffs",
    { ...challenge, extra: true },
    422,
  );
  await api(
    owner,
    "POST",
    "/controller/handoffs",
    { ...challenge, signature: device().signed({ x: 1 }).signature },
    403,
  );
  const first = claims(
    await api(owner, "POST", "/controller/handoffs", challenge),
  );
  const again = claims(
    await api(owner, "POST", "/controller/handoffs", challenge),
  );
  assert.deepEqual(again, first);
  const id = randomUUID(),
    scoped = credential(first, 1, id);
  await api(scoped, "PUT", `/controller/sessions/${id}`, start(id), 403); // Not accepted by Pi yet.
  await api(null, "POST", "/controller/handoffs/commit", proof(pi, first));
  await api(null, "POST", "/controller/handoffs/commit", proof(pi, first));
  await api(scoped, "GET", "/me", undefined, 401);
  await api(scoped, "GET", "/sessions?mode=history&scope=own", undefined, 401);
  await api(
    scoped,
    "PUT",
    `/controller/sessions/${randomUUID()}`,
    start(id),
    403,
  );
  const receipt = await api(
    scoped,
    "PUT",
    `/controller/sessions/${id}`,
    start(id),
  );
  const signedHeader = scoped.token(
    "PUT",
    `/controller/sessions/${id}`,
    start(id),
  );
  await api(
    { token: signedHeader },
    "PUT",
    `/controller/sessions/${id}`,
    { ...start(id), started_at: "2026-12-27T09:00:00Z" },
    403,
  );
  await api(
    { token: `avhub.${first.grant_id}.1.${id}.${first.upload_token}` },
    "PUT",
    `/controller/sessions/${id}`,
    start(id),
    403,
  );
  assert.deepEqual(
    await api(scoped, "PUT", `/controller/sessions/${id}`, start(id)),
    receipt,
  );
  assert.equal(
    (await db.doc(`sessions/${id}`).get()).get("user_id"),
    owner.user.user_id,
  );
  const denied = await fetch(
    `http://127.0.0.1:8180/v1/projects/${project}/databases/(default)/documents/controller_grants/${first.grant_id}`,
    { headers: { Authorization: `Bearer ${owner.token}` } },
  );
  assert.equal(denied.status, 403);
  await db.doc(`controller_devices/${pi.id}`).update({ revoked: true });
  await api(scoped, "PUT", `/controller/sessions/${id}/end`, end(id), 403);
});

test("offline handover retains old-owner backlog but forbids new recording slots under a retired grant", async () => {
  const a = await account(),
    b = await account(),
    pi = device();
  const grantA = claims(
    await api(a, "POST", "/controller/handoffs", pi.challenge(a)),
  );
  await api(null, "POST", "/controller/handoffs/commit", proof(pi, grantA));
  const first = randomUUID();
  await api(
    credential(grantA, 1, first),
    "PUT",
    `/controller/sessions/${first}`,
    start(first),
  );
  // A second local session is buffered without contacting the API.
  const buffered = randomUUID();
  const stale = pi.challenge(a, grantA, 2);
  const grantB = claims(
    await api(
      b,
      "POST",
      "/controller/handoffs",
      pi.challenge(b, grantA, 2, "PAUSED"),
    ),
  );
  await api(a, "POST", "/controller/handoffs", stale, 409);
  assert.equal(
    (await db.doc(`controller_devices/${pi.id}`).get()).get("pending_grant_id"),
    grantB.grant_id,
  );
  assert.equal(
    (await db.doc(`controller_grants/${grantA.grant_id}`).get()).get("state"),
    "active",
  );
  await api(null, "POST", "/controller/handoffs/commit", proof(pi, grantB));
  const uploadA = credential(grantA, 2, buffered);
  await api(
    uploadA,
    "PUT",
    `/controller/sessions/${buffered}`,
    start(buffered),
  );
  await api(
    uploadA,
    "PUT",
    `/controller/sessions/${buffered}/end`,
    end(buffered),
  );
  const queued = structuredClone(
    require("../../contracts/fixtures/controller-offline.json").batches.find(
      (r) => r.stream === "heart_rate",
    ),
  );
  queued.session_id = buffered;
  queued.batch_id = randomUUID();
  queued.samples = [
    {
      ...queued.samples[0],
      session_id: buffered,
      sample_id: randomUUID(),
      received_at: "2026-12-27T08:00:10Z",
    },
  ];
  await api(
    uploadA,
    "POST",
    `/controller/sessions/${buffered}/samples`,
    queued,
  );
  assert.equal(
    (await db.doc(`sessions/${buffered}`).get()).get("user_id"),
    a.user.user_id,
  );
  const forbidden = randomUUID();
  await api(
    credential(grantA, 3, forbidden),
    "PUT",
    `/controller/sessions/${forbidden}`,
    start(forbidden),
    403,
  );
  await api(
    credential(grantA, 2, forbidden),
    "PUT",
    `/controller/sessions/${forbidden}`,
    start(forbidden),
    409,
  );
  const current = randomUUID();
  await api(
    credential(grantB, 1, current),
    "PUT",
    `/controller/sessions/${current}`,
    start(current),
  );
  const resumed = claims(
    await api(
      b,
      "POST",
      "/controller/handoffs",
      pi.challenge(b, grantB, 1, "PAUSED"),
    ),
  );
  assert.equal(resumed.reuse, true);
  assert.equal(resumed.grant_id, grantB.grant_id);
  assert.equal(
    (await db.doc(`sessions/${current}`).get()).get("ended_at"),
    null,
  );
  await auth.updateUser(a.uid, { disabled: true });
  await api(
    uploadA,
    "PUT",
    `/controller/sessions/${buffered}/end`,
    end(buffered),
    403,
  );
});

test("coaches assign only approved group surfers; issued recording authority survives coach membership changes", async () => {
  const coach = await account("coach"),
    surfer = await account(),
    stranger = await account(),
    pi = device();
  await api(coach, "POST", "/controller/handoffs", pi.challenge(surfer), 403);
  const group = await api(coach, "POST", "/groups", {
    group_name: "Synthetic device training",
  });
  const invite = await api(
    coach,
    "POST",
    `/groups/${group.group_id}/invite`,
    {},
  );
  const pending = await api(
    surfer,
    "POST",
    `/groups/${group.group_id}/requests`,
    { invitation_token: invite.invitation_token, consent: true },
  );
  await api(coach, "POST", "/controller/handoffs", pi.challenge(surfer), 403);
  await api(
    coach,
    "PATCH",
    `/groups/${group.group_id}/members/${surfer.user.user_id}`,
    { action: "approve", expected_revision: pending.revision },
  );
  await api(coach, "POST", "/controller/handoffs", pi.challenge(stranger), 403);
  const granted = claims(
    await api(coach, "POST", "/controller/handoffs", pi.challenge(surfer)),
  );
  assert.equal(granted.user_id, surfer.user.user_id);
  assert.equal(granted.uid, surfer.uid);
  await db
    .doc(`relations/${group.group_id}_${coach.user.user_id}`)
    .update({ membership_status: "removed" });
  await api(coach, "POST", "/controller/handoffs", pi.challenge(surfer), 403);
  await api(null, "POST", "/controller/handoffs/commit", proof(pi, granted));
  const session = randomUUID();
  await api(
    credential(granted, 1, session),
    "PUT",
    `/controller/sessions/${session}`,
    start(session),
  );
  assert.equal(
    (await db.doc(`sessions/${session}`).get()).get("user_id"),
    surfer.user.user_id,
  );
});

test("admins assign ungrouped surfers and can browse the global surfer directory", async () => {
  const { provisionAdmin } = require("../lib/provision-admin");
  const admin = await account("coach");
  await provisionAdmin(project, admin.uid, "Synthetic assignment admin");
  const surfer = await account(),
    other = await account(),
    coach = await account("coach"),
    pi = device();
  await api(coach, "GET", "/controller/surfers", undefined, 403);
  await api(surfer, "GET", "/controller/surfers", undefined, 403);
  await api(null, "GET", "/controller/surfers", undefined, 401);
  const found = new Set();
  let next;
  do {
    const response = await api(
      admin,
      "GET",
      `/controller/surfers?limit=2${next ? `&cursor=${encodeURIComponent(next)}` : ""}`,
    );
    assert.ok(response.items.length <= 2);
    for (const item of response.items) {
      assert.equal(found.has(item.user.user_id), false);
      found.add(item.user.user_id);
      assert.deepEqual(Object.keys(item.user).sort(), [
        "display_name",
        "user_id",
      ]);
    }
    next = response.next_cursor;
  } while (next);
  assert.ok(found.has(surfer.user.user_id));
  assert.ok(found.has(other.user.user_id));
  assert.equal(found.has(admin.user.user_id), false);
  assert.equal(found.has(coach.user.user_id), false);
  const grant = claims(
    await api(admin, "POST", "/controller/handoffs", pi.challenge(surfer)),
  );
  assert.equal(grant.user_id, surfer.user.user_id);
  assert.equal(grant.uid, surfer.uid);
  await api(null, "POST", "/controller/handoffs/commit", proof(pi, grant));
  await api(
    admin,
    "POST",
    "/controller/handoffs",
    device().challenge(coach),
    403,
  );
  const unverified = await account("surfer", false);
  await api(
    admin,
    "POST",
    "/controller/handoffs",
    device().challenge(unverified),
    403,
  );
  assert.ok(
    (await api(admin, "GET", "/surfers?mode=live")).items.some(
      (row) => row.user.user_id === surfer.user.user_id,
    ),
  );
});
