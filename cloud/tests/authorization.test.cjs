// Synthetic emulator evidence only. Never run against a live project.
const { test, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
const { provisionAdmin } = require("../lib/provision-admin");
const { validate } = require("../lib/validation");
const { controllerEmulatorEnabled } = require("../lib/controller");

const project = "demo-aerovision-test";
assert.equal(
  process.env.GCLOUD_PROJECT,
  project,
  "Only the isolated test project can be reset",
);
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8180");
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, "127.0.0.1:9199");
const app = initializeApp({ projectId: project }, "authorization-tests");
const auth = getAuth(app);
const db = getFirestore(app);
const base = `http://127.0.0.1:5101/${project}/europe-west1/api/api/v1`;
const authBase = `http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/identitytoolkit.googleapis.com/v1`;

async function api(account, method, path, body, status = 200) {
  const response = await fetch(base + path, {
    method,
    headers: {
      ...(account ? { Authorization: `Bearer ${account.token}` } : {}),
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const result = await response.json();
  assert.equal(
    response.status,
    status,
    `${method} ${path}: ${JSON.stringify(result)}`,
  );
  if (status >= 400) validate("ApiError", result);
  return result;
}
async function account(role = "surfer", verified = true) {
  const email = `synthetic-${randomUUID()}@example.test`;
  const response = await fetch(`${authBase}/accounts:signUp?key=emulator-key`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      email,
      password: "Synthetic-test-password-123!",
      returnSecureToken: true,
    }),
  });
  assert.equal(response.status, 200);
  const saved = await response.json();
  await auth.updateUser(saved.localId, { emailVerified: verified });
  const result = { uid: saved.localId, token: saved.idToken, email };
  const user = await api(result, "POST", "/registration", {
    display_name: `Synthetic ${role}`,
    user_type: role,
  });
  validate("User", user);
  return { ...result, user };
}
const group = (coach, name = "Synthetic training group") =>
  api(coach, "POST", "/groups", { group_name: name });
async function signInAgain(user) {
  const response = await fetch(
    `${authBase}/accounts:signInWithPassword?key=emulator-key`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        email: user.email,
        password: "Synthetic-test-password-123!",
        returnSecureToken: true,
      }),
    },
  );
  assert.equal(response.status, 200);
  user.token = (await response.json()).idToken;
}
async function request(coach, member, groupId) {
  const invitation = await api(coach, "POST", `/groups/${groupId}/invite`, {});
  return api(member, "POST", `/groups/${groupId}/requests`, {
    invitation_token: invitation.invitation_token,
    consent: true,
  });
}
async function approve(coach, member, groupId) {
  const pending = await request(coach, member, groupId);
  return api(
    coach,
    "PATCH",
    `/groups/${groupId}/members/${member.user.user_id}`,
    { action: "approve", expected_revision: pending.revision },
  );
}
async function seedSession(owner, ended = false) {
  const id = randomUUID();
  await db.doc(`sessions/${id}`).set({
    session_id: id,
    user_id: owner.user.user_id,
    started_at: Timestamp.now(),
    ended_at: ended ? Timestamp.now() : null,
    last_received_at: null,
    display_name: "Synthetic authorization fixture",
    sharing_revision: 0,
  });
  return id;
}
async function eventually(check) {
  const deadline = Date.now() + 20_000;
  while (Date.now() < deadline) {
    if (await check()) return;
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  assert.fail("Emulator operation did not finish within 20 seconds");
}
async function event(reader, expected) {
  let text = "";
  const deadline = setTimeout(() => reader.cancel(), 10_000);
  try {
    while (!text.includes(`event: ${expected}\n`)) {
      const result = await reader.read();
      assert.equal(
        result.done,
        false,
        `Stream ended before ${expected}: ${text}`,
      );
      text += new TextDecoder().decode(result.value);
    }
    return text;
  } finally {
    clearTimeout(deadline);
  }
}

beforeEach(async () => {
  await fetch(
    `http://${process.env.FIRESTORE_EMULATOR_HOST}/emulator/v1/projects/${project}/databases/(default)/documents`,
    { method: "DELETE" },
  );
  await fetch(
    `http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/emulator/v1/projects/${project}/accounts`,
    { method: "DELETE" },
  );
});
after(async () => {
  await deleteApp(app);
});

test("Hosting serves the web client and rewrites authenticated REST requests", async () => {
  const home = await fetch("http://127.0.0.1:5150/");
  assert.equal(home.status, 200);
  assert.match(await home.text(), /flutter_bootstrap/);
  const me = await fetch("http://127.0.0.1:5150/api/v1/me");
  assert.equal(me.status, 401);
});

test("registration is idempotent, rejects admin/self-assigned UUIDs and locks profile role", async () => {
  const user = await account();
  for (const extra of [
    { user_type: "admin" },
    { user_id: randomUUID() },
    { head_coach: true },
  ]) {
    await api(
      user,
      "POST",
      "/registration",
      { display_name: "Synthetic", user_type: "coach", ...extra },
      422,
    );
  }
  const retries = await Promise.all(
    Array.from({ length: 3 }, () =>
      api(user, "POST", "/registration", {
        display_name: "Retry",
        user_type: "coach",
      }),
    ),
  );
  assert.ok(
    retries.every(
      (profile) =>
        profile.user_id === user.user.user_id && profile.user_type === "surfer",
    ),
  );
  await api(user, "PATCH", "/me", { display_name: "Synthetic updated" });
  await api(
    user,
    "PATCH",
    "/me",
    { display_name: "Elevated", user_type: "admin" },
    422,
  );
  await api(
    user,
    "PATCH",
    "/me",
    { display_name: "Changed", email: "other@example.test" },
    422,
  );
  assert.equal((await api(user, "GET", "/me")).user.user_type, "surfer");
});

test("missing, invalid and disabled credentials cannot read application data", async () => {
  await api(null, "GET", "/me", undefined, 401);
  await api({ token: "invalid" }, "GET", "/groups", undefined, 401);
  const user = await account();
  await auth.updateUser(user.uid, { disabled: true });
  await api(user, "GET", "/me", undefined, 401);
});

test("group creation atomically assigns an approved Head Coach; surfers cannot create groups", async () => {
  const coach = await account("coach");
  const created = await group(coach);
  const membership = await db
    .doc(`relations/${created.group_id}_${coach.user.user_id}`)
    .get();
  validate(
    "Membership",
    JSON.parse(
      JSON.stringify({
        ...membership.data(),
        requested_at: membership.get("requested_at").toDate().toISOString(),
        reviewed_at: membership.get("reviewed_at").toDate().toISOString(),
      }),
    ),
  );
  assert.equal(membership.get("membership_status"), "approved");
  assert.equal(created.head_coach_user_id, coach.user.user_id);
  const surfer = await account();
  await api(surfer, "POST", "/groups", { group_name: "Forbidden" }, 403);
});

test("email verification and explicit consent precede membership requests", async () => {
  const coach = await account("coach");
  const unverified = await account("surfer", false);
  const created = await group(coach);
  const invitation = await api(
    coach,
    "POST",
    `/groups/${created.group_id}/invite`,
    {},
  );
  const body = { invitation_token: invitation.invitation_token, consent: true };
  await api(
    unverified,
    "POST",
    `/groups/${created.group_id}/requests`,
    body,
    403,
  );
  await auth.updateUser(unverified.uid, { emailVerified: true });
  await api(
    unverified,
    "POST",
    `/groups/${created.group_id}/requests`,
    { ...body, consent: false },
    422,
  );
  const pending = await api(
    unverified,
    "POST",
    `/groups/${created.group_id}/requests`,
    body,
  );
  assert.equal(pending.membership_status, "pending");
  const again = await api(
    unverified,
    "POST",
    `/groups/${created.group_id}/requests`,
    body,
  );
  assert.equal(again.revision, pending.revision);
});

test("invitation previews expose limited data, expire and are scoped to their group", async () => {
  const coach = await account("coach");
  const outsider = await account();
  const created = await group(coach);
  const invitation = await api(
    coach,
    "POST",
    `/groups/${created.group_id}/invite`,
    {},
  );
  const body = { invitation_token: invitation.invitation_token };
  const preview = await api(outsider, "POST", "/groups/join-preview", body);
  assert.deepEqual(Object.keys(preview).sort(), [
    "group_id",
    "group_name",
    "head_coach_name",
  ]);
  const invitations = await db.collection("invitations").get();
  assert.ok(
    !JSON.stringify(invitations.docs.map((item) => item.data())).includes(
      invitation.invitation_token,
    ),
  );
  const other = await group(coach, "Other group");
  await api(
    outsider,
    "POST",
    `/groups/${other.group_id}/requests`,
    { ...body, consent: true },
    404,
  );
  await invitations.docs[0].ref.update({ expires_at: Timestamp.fromMillis(0) });
  await api(outsider, "POST", "/groups/join-preview", body, 404);
});

test("pending users cannot list members or read group session metadata", async () => {
  const coach = await account("coach");
  const surfer = await account();
  const outsider = await account("coach");
  const created = await group(coach);
  await approve(coach, surfer, created.group_id);
  const session = await seedSession(surfer);
  const pending = await request(coach, outsider, created.group_id);
  await api(
    outsider,
    "GET",
    `/groups/${created.group_id}/members`,
    undefined,
    404,
  );
  await api(outsider, "GET", `/sessions/${session}`, undefined, 404);
  assert.deepEqual(
    (await api(outsider, "GET", "/surfers?mode=live")).items,
    [],
  );
  assert.deepEqual(
    (await api(outsider, "GET", "/sessions?mode=live")).items,
    [],
  );
  await api(
    coach,
    "PATCH",
    `/groups/${created.group_id}/members/${outsider.user.user_id}`,
    { action: "approve", expected_revision: pending.revision },
  );
  await api(outsider, "GET", `/sessions/${session}`);
});

test("ordinary coaches and unassigned admins cannot manage membership", async () => {
  const head = await account("coach");
  const other = await account("coach");
  const surfer = await account();
  const created = await group(head);
  await approve(head, other, created.group_id);
  const pending = await request(head, surfer, created.group_id);
  await api(
    other,
    "GET",
    `/groups/${created.group_id}/requests`,
    undefined,
    404,
  );
  await api(
    other,
    "PATCH",
    `/groups/${created.group_id}/members/${surfer.user.user_id}`,
    { action: "approve", expected_revision: pending.revision },
    404,
  );
  await provisionAdmin(project, other.uid, "Synthetic admin");
  await signInAgain(other);
  await api(other, "POST", `/groups/${created.group_id}/invite`, {}, 404);
});

test("stale reviews cannot approve a rejected and resubmitted request", async () => {
  const coach = await account("coach");
  const surfer = await account();
  const created = await group(coach);
  const first = await request(coach, surfer, created.group_id);
  await api(
    coach,
    "PATCH",
    `/groups/${created.group_id}/members/${surfer.user.user_id}`,
    { action: "reject", expected_revision: first.revision },
  );
  const next = await request(coach, surfer, created.group_id);
  await api(
    coach,
    "PATCH",
    `/groups/${created.group_id}/members/${surfer.user.user_id}`,
    { action: "approve", expected_revision: first.revision },
    409,
  );
  await api(
    coach,
    "PATCH",
    `/groups/${created.group_id}/members/${surfer.user.user_id}`,
    { action: "approve", expected_revision: next.revision },
  );
});

test("Head Coach must transfer to another approved coach before leaving", async () => {
  const head = await account("coach");
  const next = await account("coach");
  const surfer = await account();
  const created = await group(head);
  await approve(head, next, created.group_id);
  await approve(head, surfer, created.group_id);
  await api(
    head,
    "POST",
    `/groups/${created.group_id}/leave`,
    { expected_revision: 1 },
    409,
  );
  await api(
    head,
    "POST",
    `/groups/${created.group_id}/head-coach-transfer`,
    { new_head_coach_user_id: surfer.user.user_id },
    422,
  );
  await api(head, "POST", `/groups/${created.group_id}/head-coach-transfer`, {
    new_head_coach_user_id: next.user.user_id,
  });
  await api(head, "POST", `/groups/${created.group_id}/invite`, {}, 404);
  await api(next, "POST", `/groups/${created.group_id}/invite`, {});
  await api(head, "POST", `/groups/${created.group_id}/leave`, {
    expected_revision: 1,
  });
  await eventually(
    async () =>
      (
        await db
          .doc(`membership_cleanup/${created.group_id}_${head.user.user_id}`)
          .get()
      ).get("status") === "done",
  );
});

test("concurrent transfer and removal preserve an approved Head Coach", async () => {
  const head = await account("coach");
  const target = await account("coach");
  const created = await group(head);
  const member = await approve(head, target, created.group_id);
  const responses = await Promise.all([
    fetch(`${base}/groups/${created.group_id}/head-coach-transfer`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${head.token}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ new_head_coach_user_id: target.user.user_id }),
    }),
    fetch(`${base}/groups/${created.group_id}/members/${target.user.user_id}`, {
      method: "PATCH",
      headers: {
        Authorization: `Bearer ${head.token}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        action: "remove",
        expected_revision: member.revision,
      }),
    }),
  ]);
  assert.equal(
    responses.filter((response) => response.status === 200).length,
    1,
  );
  const saved = await db.doc(`groups/${created.group_id}`).get();
  const current = await db
    .doc(`relations/${created.group_id}_${saved.get("head_coach_user_id")}`)
    .get();
  assert.equal(current.get("membership_status"), "approved");
  assert.equal(current.get("user_type"), "coach");
  const lock = db.doc(
    `membership_cleanup/${created.group_id}_${target.user.user_id}`,
  );
  if ((await lock.get()).exists)
    await eventually(async () => (await lock.get()).get("status") === "done");
});

test("multiple groups grant access independently and removal revokes only its own grant", async () => {
  const head = await account("coach");
  const viewer = await account("coach");
  const surfer = await account();
  const first = await group(head);
  const second = await group(head, "Second synthetic group");
  const viewerFirst = await approve(head, viewer, first.group_id);
  const viewerSecond = await approve(head, viewer, second.group_id);
  await approve(head, surfer, first.group_id);
  await approve(head, surfer, second.group_id);
  const session = await seedSession(surfer);
  await api(
    head,
    "PATCH",
    `/groups/${first.group_id}/members/${viewer.user.user_id}`,
    { action: "remove", expected_revision: viewerFirst.revision },
  );
  await api(viewer, "GET", `/sessions/${session}`);
  await api(
    head,
    "PATCH",
    `/groups/${second.group_id}/members/${viewer.user.user_id}`,
    { action: "remove", expected_revision: viewerSecond.revision },
  );
  await api(viewer, "GET", `/sessions/${session}`, undefined, 404);
  assert.deepEqual((await api(viewer, "GET", "/groups")).items, []);
  for (const g of [first, second])
    await eventually(
      async () =>
        (
          await db
            .doc(`membership_cleanup/${g.group_id}_${viewer.user.user_id}`)
            .get()
        ).get("status") === "done",
    );
});

test("leaving clears old sharing in bounded jobs, including open sessions, without deleting sessions", async () => {
  const head = await account("coach");
  const surfer = await account();
  const created = await group(head);
  const member = await approve(head, surfer, created.group_id);
  const sessions = await Promise.all(
    Array.from({ length: 28 }, () => seedSession(surfer)),
  );
  await Promise.all(
    sessions.map((id) =>
      db
        .doc(`sessions/${id}/group_access/${created.group_id}`)
        .set({ group_id: created.group_id }),
    ),
  );
  await db
    .doc(
      `users/${surfer.user.user_id}/default_share_groups/${created.group_id}`,
    )
    .set({ group_id: created.group_id });
  await db.doc(`user_settings/${surfer.user.user_id}`).set({ revision: 2 });
  await api(surfer, "POST", `/groups/${created.group_id}/leave`, {
    expected_revision: member.revision,
  });
  await eventually(
    async () =>
      (
        await db
          .doc(`membership_cleanup/${created.group_id}_${surfer.user.user_id}`)
          .get()
      ).get("status") === "done",
  );
  for (const id of sessions) {
    assert.equal(
      (await db.doc(`sessions/${id}/group_access/${created.group_id}`).get())
        .exists,
      false,
    );
    assert.equal(
      (await db.doc(`sessions/${id}`).get()).get("sharing_revision"),
      1,
    );
  }
  assert.equal(
    (
      await db
        .doc(
          `users/${surfer.user.user_id}/default_share_groups/${created.group_id}`,
        )
        .get()
    ).exists,
    false,
  );
  assert.equal(
    (await db.doc(`user_settings/${surfer.user.user_id}`).get()).get(
      "revision",
    ),
    3,
  );
  await approve(head, surfer, created.group_id);
  assert.equal(
    (
      await db
        .doc(`sessions/${sessions[0]}/group_access/${created.group_id}`)
        .get()
    ).exists,
    false,
  );
});

test("admin provisioning keeps a stable UUID and grants global session reads only", async () => {
  const admin = await account("coach");
  const first = await provisionAdmin(
    project,
    admin.uid,
    "Synthetic administrator",
  );
  const second = await provisionAdmin(
    project,
    admin.uid,
    "Synthetic administrator",
  );
  assert.equal(first.user_id, admin.user.user_id);
  assert.equal(first.user_id, second.user_id);
  await signInAgain(admin);
  assert.equal((await api(admin, "GET", "/me")).user.user_type, "admin");
  const surfer = await account();
  const session = await seedSession(surfer);
  assert.equal(
    (await api(admin, "GET", `/sessions/${session}`)).owner.user_id,
    surfer.user.user_id,
  );
  assert.ok(
    (await api(admin, "GET", "/surfers?mode=live")).items.some(
      (row) => row.user.user_id === surfer.user.user_id,
    ),
  );
  assert.ok(
    (await api(admin, "GET", "/sessions?mode=live")).items.some(
      (row) => row.session.session_id === session,
    ),
  );
  await api(
    admin,
    "PATCH",
    `/sessions/${session}`,
    { display_name: "Not the owner" },
    404,
  );
  await assert.rejects(provisionAdmin(project, surfer.uid, "Unsafe promotion"));
});

test("surfers can read only their own ended metadata, with no live access", async () => {
  const owner = await account();
  const peer = await account();
  await api(
    owner,
    "GET",
    `/sessions/${await seedSession(owner)}`,
    undefined,
    404,
  );
  const ended = await seedSession(owner, true);
  await api(owner, "GET", `/sessions/${ended}`);
  await api(peer, "GET", `/sessions/${ended}`, undefined, 404);
});

test("pagination returns each membership once and lists never expose emails", async () => {
  const head = await account("coach");
  const first = await group(head);
  await group(head, "Second");
  const one = await api(head, "GET", "/groups?limit=1");
  const two = await api(
    head,
    "GET",
    `/groups?limit=1&cursor=${one.next_cursor}`,
  );
  assert.notEqual(one.items[0].group.group_id, two.items[0].group.group_id);
  assert.equal(two.next_cursor, null);
  const members = await api(head, "GET", `/groups/${first.group_id}/members`);
  assert.ok(!JSON.stringify(members).includes(head.email));
  await api(head, "GET", "/groups?limit=101", undefined, 422);
  await api(head, "GET", "/groups?cursor=invalid", undefined, 422);
});

test("SSE authenticates headers, requests reconciliation on reconnect and rechecks access before delivery", async () => {
  const user = await account("coach");
  await api(null, "GET", `/groups/events?token=${user.token}`, undefined, 401);
  const response = await fetch("http://127.0.0.1:5150/api/v1/groups/events", {
    headers: {
      Authorization: `Bearer ${user.token}`,
      "Last-Event-ID": "missed-cursor",
    },
  });
  assert.equal(response.status, 200);
  assert.match(response.headers.get("content-type"), /text\/event-stream/);
  const reader = response.body.getReader();
  await event(reader, "sync_required");
  await auth.updateUser(user.uid, { disabled: true });
  await event(reader, "access_revoked");
  await reader.cancel();
});

test("Firestore rules deny direct reads, queries and writes for anonymous users and forged admins", async () => {
  const user = await account();
  await auth.setCustomUserClaims(user.uid, { admin: true, user_type: "admin" });
  const signIn = await fetch(
    `${authBase}/accounts:signInWithPassword?key=emulator-key`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        email: user.email,
        password: "Synthetic-test-password-123!",
        returnSecureToken: true,
      }),
    },
  );
  const signed = await signIn.json();
  assert.ok(signed.idToken);
  const firestore = `http://${process.env.FIRESTORE_EMULATOR_HOST}/v1/projects/${project}/databases/(default)/documents`;
  for (const token of [null, signed.idToken]) {
    const headers = token ? { Authorization: `Bearer ${token}` } : {};
    for (const path of [
      "users/private",
      "groups/private",
      "auth_identities/private",
      "relations/private",
      "sessions/private",
      "sessions/private/atlas_samples/private",
      "system_logs/private",
      "cleanup_jobs/private",
      "sharing_jobs/private",
      "sharing_bulk/private",
      "session_creations/private",
      "users/private/sharing_requests/private",
      "user_settings/private",
      "users/private/layouts/telemetry_live_single",
      "users/private/default_share_groups/private",
    ]) {
      assert.equal(
        (await fetch(`${firestore}/${path}`, { headers })).status,
        403,
      );
      assert.equal(
        (
          await fetch(`${firestore}/${path}`, {
            method: "PATCH",
            headers: { ...headers, "Content-Type": "application/json" },
            body: JSON.stringify({
              fields: { user_type: { stringValue: "admin" } },
            }),
          })
        ).status,
        403,
      );
    }
    assert.equal(
      (
        await fetch(`${firestore}:runQuery`, {
          method: "POST",
          headers: { ...headers, "Content-Type": "application/json" },
          body: JSON.stringify({
            structuredQuery: { from: [{ collectionId: "users" }] },
          }),
        })
      ).status,
      403,
    );
  }
});

test("settings persist for every role across sign-in and independent clients", async () => {
  for (const role of ["coach", "surfer", "admin"]) {
    const user = await account(role === "admin" ? "coach" : role);
    if (role === "admin") {
      await provisionAdmin(project, user.uid, "Synthetic admin");
      await signInAgain(user);
    }
    const first = await api(user, "GET", "/settings?timezone=Asia%2FJerusalem");
    assert.equal(first.settings.speed_unit, "kmh");
    assert.equal(first.settings.theme, "light");
    assert.equal(first.settings.timezone, "Asia/Jerusalem");
    const saved = await api(user, "PATCH", "/settings", {
      expected_revision: 0,
      theme: "dark",
      speed_unit: "knt",
      timezone: "Europe/London",
      data_preferences: {
        ...first.settings.data_preferences,
        recent_window_minutes: 15,
      },
    });
    assert.equal(saved.settings.revision, 1);
    const login = await fetch(
      `${authBase}/accounts:signInWithPassword?key=emulator-key`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          email: user.email,
          password: "Synthetic-test-password-123!",
          returnSecureToken: true,
        }),
      },
    );
    const token = (await login.json()).idToken;
    const otherClient = await api(
      { token },
      "GET",
      "/settings?timezone=America%2FNew_York",
    );
    assert.deepEqual(otherClient.settings, saved.settings);
    const stranger = await account();
    assert.equal(
      (await api(stranger, "GET", "/settings")).settings.theme,
      "light",
    );
    await api(
      user,
      "PATCH",
      "/settings",
      { expected_revision: 1, theme: "light", user_id: stranger.user.user_id },
      422,
    );
  }
});

test("concurrent settings saves return one conflict and never silently overwrite", async () => {
  const user = await account();
  await api(user, "GET", "/settings");
  const responses = await Promise.all(
    ["dark", "light"].map((theme) =>
      fetch(`${base}/settings`, {
        method: "PATCH",
        headers: {
          Authorization: `Bearer ${user.token}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ expected_revision: 0, theme }),
      }),
    ),
  );
  assert.deepEqual(
    responses.map((response) => response.status).sort(),
    [200, 409],
  );
  const current = await api(user, "GET", "/settings");
  await api(
    user,
    "PATCH",
    "/settings",
    { expected_revision: 0, speed_unit: "mps" },
    409,
  );
  assert.deepEqual(
    (await api(user, "GET", "/settings")).settings,
    current.settings,
  );
});

test("settings reject invalid fields and protect administrator log defaults", async () => {
  const user = await account("coach");
  const original = await api(user, "GET", "/settings");
  const preferences = original.settings.data_preferences;
  for (const fields of [
    { speed_unit: "knots" },
    { timezone: "IST" },
    { timezone: "Invalid/Zone" },
    { data_preferences: { ...preferences, default_metrics: ["unknown"] } },
    { data_preferences: { ...preferences, precision_by_metric: { speed: 4 } } },
    { data_preferences: { ...preferences, server_limit: 999999 } },
  ]) {
    await api(
      user,
      "PATCH",
      "/settings",
      { expected_revision: 0, ...fields },
      422,
    );
  }
  const admin = await account("coach");
  await api(admin, "GET", "/settings");
  await provisionAdmin(project, admin.uid, "Synthetic admin");
  await signInAgain(admin);
  const adminSettings = await api(admin, "GET", "/settings");
  const log = adminSettings.settings.data_preferences.log_display;
  assert.ok(log.level_filters.includes("UNKNOWN"));
  await api(
    user,
    "PATCH",
    "/settings",
    {
      expected_revision: 0,
      data_preferences: { ...preferences, log_display: log },
    },
    403,
  );
  await api(
    admin,
    "PATCH",
    "/settings",
    {
      expected_revision: 0,
      data_preferences: {
        ...adminSettings.settings.data_preferences,
        log_display: { ...log, visible_columns: ["password"] },
      },
    },
    422,
  );
  await api(admin, "PATCH", "/settings", {
    expected_revision: 0,
    data_preferences: {
      ...adminSettings.settings.data_preferences,
      log_display: { ...log, wrap_messages: true, level_filters: ["ERROR"] },
    },
  });
  assert.deepEqual(
    (await api(user, "GET", "/settings")).settings,
    original.settings,
  );
});

test("sharing defaults are surfer-only, membership-checked and share settings concurrency", async () => {
  const head = await account("coach");
  const surfer = await account();
  const created = await group(head);
  const membership = await approve(head, surfer, created.group_id);
  const first = await api(surfer, "GET", "/settings");
  assert.deepEqual(
    (await api(surfer, "GET", "/sharing-defaults")).group_ids,
    [],
  );
  await api(head, "GET", "/sharing-defaults", undefined, 403);
  await api(
    surfer,
    "PUT",
    "/sharing-defaults",
    {
      group_ids: [randomUUID()],
      expected_settings_revision: first.settings.revision,
    },
    422,
  );
  const shared = await api(surfer, "PUT", "/sharing-defaults", {
    group_ids: [created.group_id],
    expected_settings_revision: 0,
  });
  assert.equal(shared.settings_revision, 1);
  await api(
    surfer,
    "PATCH",
    "/settings",
    { theme: "dark", expected_revision: 0 },
    409,
  );
  await api(surfer, "PATCH", "/settings", {
    theme: "dark",
    expected_revision: 1,
  });
  await api(
    surfer,
    "PUT",
    "/sharing-defaults",
    { group_ids: [], expected_settings_revision: 1 },
    409,
  );
  await api(
    head,
    "PATCH",
    `/groups/${created.group_id}/members/${surfer.user.user_id}`,
    { action: "remove", expected_revision: membership.revision },
  );
  assert.deepEqual(
    (await api(surfer, "GET", "/sharing-defaults")).group_ids,
    [],
  );
  await eventually(
    async () =>
      (
        await db
          .doc(`membership_cleanup/${created.group_id}_${surfer.user.user_id}`)
          .get()
      ).get("status") === "done",
  );
  const current = await api(surfer, "GET", "/settings");
  await api(
    surfer,
    "PUT",
    "/sharing-defaults",
    {
      group_ids: [created.group_id],
      expected_settings_revision: current.settings.revision,
    },
    422,
  );
});

test("saved layouts are role-scoped, private and reset without revision reuse", async () => {
  const surfer = await account();
  const coach = await account("coach");
  assert.equal((await api(surfer, "GET", "/layouts")).items.length, 2);
  assert.equal((await api(coach, "GET", "/layouts")).items.length, 4);
  await api(surfer, "GET", "/layouts/telemetry_live_single", undefined, 403);
  await api(
    coach,
    "POST",
    "/layouts/admin_logs_live/reset",
    { expected_revision: 0 },
    403,
  );
  const context = "telemetry_history_single";
  const original = await api(surfer, "GET", `/layouts/${context}`);
  assert.equal(original.revision, 0);
  const saved = await api(surfer, "POST", `/layouts/${context}/reset`, {
    expected_revision: 0,
  });
  assert.equal(saved.revision, 1);
  await api(
    surfer,
    "POST",
    `/layouts/${context}/reset`,
    { expected_revision: 0 },
    409,
  );
  assert.equal((await api(coach, "GET", `/layouts/${context}`)).revision, 0);
  const reset = await api(surfer, "POST", `/layouts/${context}/reset`, {
    expected_revision: 1,
  });
  assert.equal(reset.revision, 2);
  assert.equal(reset.layout_id, saved.layout_id);
});

test("real upload routes are disconnected", async () => {
  const user = await account("coach");
  for (const path of ["/sessions", "/ingest", "/uploads", "/logs"])
    await api(user, "POST", path, {}, 404);
});

async function sessionPages(user, query) {
  const items = [];
  let cursor;
  do {
    const page = await api(
      user,
      "GET",
      `/sessions?${query}${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ""}`,
    );
    for (const item of page.items) validate("SessionMetadata", item);
    items.push(...page.items);
    cursor = page.next_cursor;
  } while (cursor);
  return items;
}

test("session browsing deduplicates common groups and keeps live/history separate", async () => {
  const head = await account("coach");
  const surfer = await account();
  const outsider = await account();
  const first = await group(head, "Synthetic north");
  const second = await group(head, "Synthetic south");
  await approve(head, surfer, first.group_id);
  await approve(head, surfer, second.group_id);
  const open = await seedSession(surfer);
  const ended = await seedSession(surfer, true);
  await seedSession(outsider, true);
  const people = await api(
    head,
    "GET",
    "/surfers?mode=history&scope=authorized",
  );
  assert.equal(people.items.length, 1);
  assert.equal(people.items[0].matching_groups.length, 2);
  assert.ok(!JSON.stringify(people).includes(surfer.email));
  for (const g of [null, first.group_id, second.group_id]) {
    const found = await sessionPages(
      head,
      `mode=history&scope=authorized&limit=1${g ? `&group_id=${g}` : ""}`,
    );
    assert.deepEqual(
      found.map((v) => v.session.session_id),
      [ended],
    );
    assert.equal(found[0].matching_groups.length, 2);
    assert.equal(found[0].capabilities.can_rename, false);
  }
  assert.deepEqual(
    (await sessionPages(head, "mode=live&scope=authorized")).map(
      (v) => v.session.session_id,
    ),
    [open],
  );
  await api(
    head,
    "GET",
    `/sessions?mode=history&group_id=${randomUUID()}`,
    undefined,
    404,
  );
  await api(
    head,
    "GET",
    `/sessions?mode=history&surfer_id=${outsider.user.user_id}`,
    undefined,
    404,
  );
});

test("surfer shared history requires an ended session, explicit grant and two approved memberships", async () => {
  const head = await account("coach");
  const owner = await account();
  const peer = await account();
  const created = await group(head);
  await approve(head, owner, created.group_id);
  const peerMember = await approve(head, peer, created.group_id);
  const privateId = await seedSession(owner, true);
  const ended = await seedSession(owner, true);
  const open = await seedSession(owner);
  for (const id of [ended, open])
    await db
      .doc(`sessions/${id}/group_access/${created.group_id}`)
      .set({ group_id: created.group_id });
  const query = "mode=history&scope=shared&limit=1";
  assert.deepEqual(
    (await sessionPages(peer, query)).map((v) => v.session.session_id),
    [ended],
  );
  await api(peer, "GET", `/sessions/${privateId}`, undefined, 404);
  await api(peer, "GET", `/sessions/${open}`, undefined, 404);
  await api(peer, "GET", "/sessions?mode=live&scope=shared", undefined, 403);
  await api(
    peer,
    "GET",
    "/sessions?scope=own&surfer_id=" + owner.user.user_id,
    undefined,
    404,
  );
  await db.doc(`sessions/${ended}/group_access/${created.group_id}`).delete();
  await api(peer, "GET", `/sessions/${ended}`, undefined, 404);
  assert.deepEqual(await sessionPages(peer, query), []);
  await db
    .doc(`sessions/${ended}/group_access/${created.group_id}`)
    .set({ group_id: created.group_id });
  await api(
    head,
    "PATCH",
    `/groups/${created.group_id}/members/${peer.user.user_id}`,
    { action: "remove", expected_revision: peerMember.revision },
  );
  await api(peer, "GET", `/sessions/${ended}`, undefined, 404);
  assert.deepEqual(await sessionPages(peer, query), []);
  await eventually(
    async () =>
      (
        await db
          .doc(`membership_cleanup/${created.group_id}_${peer.user.user_id}`)
          .get()
      ).get("status") === "done",
  );
});

test("own ended sessions survive leaving every group; only the owner may rename or clear names", async () => {
  const head = await account("coach");
  const owner = await account();
  const peer = await account();
  const created = await group(head);
  const membership = await approve(head, owner, created.group_id);
  await approve(head, peer, created.group_id);
  const id = await seedSession(owner, true);
  const original = (await db.doc(`sessions/${id}`).get()).data();
  await db
    .doc(`sessions/${id}/group_access/${created.group_id}`)
    .set({ group_id: created.group_id });
  for (const user of [head, peer])
    await api(
      user,
      "PATCH",
      `/sessions/${id}`,
      { display_name: "Cannot edit" },
      404,
    );
  for (const fields of [
    { display_name: " " },
    { display_name: "x".repeat(81) },
    { display_name: "Name", user_id: peer.user.user_id },
    { ended_at: null },
  ])
    await api(owner, "PATCH", `/sessions/${id}`, fields, 422);
  await api(owner, "PATCH", `/sessions/${id}`, {
    display_name: "Synthetic renamed training",
  });
  assert.equal(
    (await api(owner, "GET", `/sessions/${id}`)).session.display_name,
    "Synthetic renamed training",
  );
  await api(owner, "PATCH", `/sessions/${id}`, { display_name: null });
  const saved = (await db.doc(`sessions/${id}`).get()).data();
  assert.deepEqual({ ...saved, display_name: original.display_name }, original);
  await api(owner, "POST", `/groups/${created.group_id}/leave`, {
    expected_revision: membership.revision,
  });
  assert.deepEqual(
    (await sessionPages(owner, "mode=history&scope=own")).map(
      (v) => v.session.session_id,
    ),
    [id],
  );
  await api(head, "GET", `/sessions/${id}`, undefined, 404);
  await api(peer, "GET", `/sessions/${id}`, undefined, 404);
  await eventually(
    async () =>
      (
        await db
          .doc(`membership_cleanup/${created.group_id}_${owner.user.user_id}`)
          .get()
      ).get("status") === "done",
  );
});

test("session pagination uses start time plus ID, inclusive UTC bounds and filter-bound cursors", async () => {
  const head = await account("coach");
  const owner = await account();
  const created = await group(head);
  await approve(head, owner, created.group_id);
  const ids = [];
  for (let i = 0; i < 4; i++) {
    const id = await seedSession(owner, true);
    await db.doc(`sessions/${id}`).update({
      started_at: Timestamp.fromDate(new Date("2026-12-11T22:00:00Z")),
      ended_at: Timestamp.fromDate(new Date("2026-12-12T00:00:00Z")),
    });
    ids.push(id);
  }
  const bounds =
    "mode=history&scope=authorized&limit=1&from=2026-12-12T00%3A00%3A00%2B02%3A00&to=2026-12-11T22%3A00%3A00Z";
  const views = await sessionPages(head, bounds);
  assert.deepEqual(
    views.map((v) => v.session.session_id),
    ids.sort().reverse(),
  );
  const first = await api(head, "GET", `/sessions?${bounds}`);
  await api(
    head,
    "GET",
    `/sessions?mode=live&cursor=${first.next_cursor}`,
    undefined,
    422,
  );
  for (const q of [
    "from=2026-12-12",
    "from=2026-12-13T00:00:00Z&to=2026-12-12T00:00:00Z",
    "limit=101",
    "cursor=invalid",
    "mode=history&recent=true",
    "user_id=" + owner.user.user_id,
  ])
    await api(head, "GET", "/sessions?" + q, undefined, 422);
  assert.deepEqual(
    await sessionPages(head, "mode=history&from=2026-12-12T00:00:00Z"),
    [],
  );
});

test("open session upload health never changes its recording lifecycle", async () => {
  const head = await account("coach");
  const owner = await account();
  const created = await group(head);
  await approve(head, owner, created.group_id);
  const id = await seedSession(owner);
  const path = `/sessions/${id}`;
  assert.equal((await api(head, "GET", path)).upload_health, "never");
  await db
    .doc(`sessions/${id}`)
    .update({ last_received_at: Timestamp.fromMillis(Date.now() - 60000) });
  assert.equal((await api(head, "GET", path)).upload_health, "stale");
  assert.equal((await sessionPages(head, "mode=live")).length, 1);
  assert.deepEqual(await sessionPages(head, "mode=live&recent=true"), []);
  await db.doc(`sessions/${id}`).update({ last_received_at: Timestamp.now() });
  assert.equal((await sessionPages(head, "mode=live&recent=true")).length, 1);
  await db
    .doc(`sessions/${id}`)
    .update({ last_received_at: Timestamp.fromMillis(Date.now() + 60000) });
  assert.equal((await api(head, "GET", path)).upload_health, "timing_issue");
  assert.deepEqual(await sessionPages(head, "mode=live&recent=true"), []);
  assert.equal((await db.doc(`sessions/${id}`).get()).get("ended_at"), null);
});

test("session pages merge more than thirty authorized owners without duplicates or omissions", async () => {
  const head = await account("coach");
  const created = await group(head);
  const sessionIds = [];
  const batch = db.batch();
  for (let i = 0; i < 31; i++) {
    const userId = randomUUID();
    const id = randomUUID();
    sessionIds.push(id);
    batch.create(db.doc(`users/${userId}`), {
      user_id: userId,
      display_name: `Synthetic owner ${i}`,
      user_type: "surfer",
    });
    batch.create(db.doc(`relations/${created.group_id}_${userId}`), {
      user_id: userId,
      group_id: created.group_id,
      user_type: "surfer",
      membership_status: "approved",
    });
    batch.create(db.doc(`sessions/${id}`), {
      session_id: id,
      user_id: userId,
      display_name: null,
      started_at: Timestamp.fromMillis(1000),
      ended_at: Timestamp.fromMillis(2000),
      last_received_at: null,
      sharing_revision: 0,
    });
  }
  await batch.commit();
  const found = await sessionPages(head, "mode=history&limit=7");
  assert.deepEqual(
    found.map((v) => v.session.session_id),
    sessionIds.sort().reverse(),
  );
});

test("session cursors preserve sub-millisecond Firestore timestamps", async () => {
  const head = await account("coach");
  const owner = await account();
  const created = await group(head);
  await approve(head, owner, created.group_id);
  const ids = [];
  for (const nanos of [1000, 2000, 3000]) {
    const id = await seedSession(owner, true);
    ids.push(id);
    await db
      .doc(`sessions/${id}`)
      .update({ started_at: new Timestamp(1000, nanos) });
    assert.equal(
      (await db.doc(`sessions/${id}`).get()).get("started_at").nanoseconds,
      nanos,
    );
  }
  assert.deepEqual(
    (await sessionPages(head, "mode=history&limit=1")).map(
      (v) => v.session.session_id,
    ),
    ids.reverse(),
  );
});

async function telemetryFixture() {
  const coach = await account("coach"),
    owner = await account();
  const created = await group(coach);
  await approve(coach, owner, created.group_id);
  return { coach, owner, created, id: await seedSession(owner) };
}
async function sample(session, stream, at, fields = {}, id = randomUUID()) {
  const base = {
    sample_id: id,
    session_id: session,
    received_at: Timestamp.fromMillis(at),
  };
  const data =
    stream === "atlas"
      ? {
          trim_raw_deg: null,
          heel_raw_deg: null,
          sog_mps: null,
          latitude: null,
          longitude: null,
          heading_deg: null,
          cog_deg: null,
        }
      : stream === "heart_rate"
        ? {
            bpm: 80,
            contact_detected: null,
            energy_expended_kj: null,
            rr_intervals_ms: [],
          }
        : {
            acc: null,
            gyro: null,
            mag: null,
            source_timestamp_ns: null,
            source_clock: null,
          };
  await db
    .doc(`sessions/${session}/${stream}_samples/${id}`)
    .set({ ...base, ...data, ...fields });
  return id;
}
const rawRange = (stream, from, to, extra = "") =>
  `stream=${stream}&from=${new Date(from).toISOString()}&to=${new Date(to).toISOString()}${extra}`;

test("latest telemetry keeps independent stream times, zero, newest nulls, invalid numbers and future issues", async () => {
  const { coach, id } = await telemetryFixture();
  const now = Date.now();
  await sample(id, "atlas", now - 1000, {
    sog_mps: 0,
    heel_raw_deg: 190,
    heading_deg: 20,
  });
  await sample(id, "heart_rate", now - 60000, { bpm: 90 });
  let latest = await api(coach, "GET", `/sessions/${id}/latest`);
  validate("LatestSnapshot", latest);
  assert.equal(latest.metrics.speed.value, 0);
  assert.equal(latest.metrics.heel.value, 190);
  assert.equal(latest.streams.heart_rate.freshness, "stale");
  assert.equal(latest.streams.motion.freshness, "never");
  assert.equal(latest.metrics.acc_x.sample_id, null);
  assert.notEqual(
    latest.metrics.heart_rate.observed_at,
    latest.metrics.speed.observed_at,
  );
  const newest = await sample(id, "atlas", now, {
    sog_mps: null,
    heel_raw_deg: NaN,
    heading_deg: 0,
  });
  await sample(id, "atlas", now - 500, { sog_mps: 19 }); // buffered older upload
  latest = await api(coach, "GET", `/sessions/${id}/latest`);
  assert.equal(latest.metrics.speed.sample_id, newest);
  assert.equal(latest.metrics.speed.value, null);
  assert.equal(latest.metrics.speed.availability, "missing");
  assert.equal(latest.metrics.heel.availability, "invalid");
  assert.equal(latest.metrics.heading.value, 0);
  await sample(id, "motion", now, {
    acc: { x: 0, y: 1, z: 2 },
    gyro: null,
    source_timestamp_ns: "9007199254740993",
    source_clock: "synthetic-monotonic",
  });
  latest = await api(coach, "GET", `/sessions/${id}/latest`);
  assert.equal(latest.metrics.acc_x.value, 0);
  assert.equal(latest.metrics.gyro_x.availability, "missing");
  assert.equal(latest.streams.motion.source_timestamp_ns, "9007199254740993");
  await sample(id, "atlas", now + 60000, { sog_mps: 5 });
  latest = await api(coach, "GET", `/sessions/${id}/latest`);
  validate("LatestSnapshot", latest);
  assert.equal(latest.metrics.speed.availability, "timing_issue");
  assert.equal(latest.metrics.speed.value, null);
  assert.equal(latest.streams.atlas.freshness, "timing_issue");
});

test("raw samples paginate by time and ID with inclusive bounds and retry deduplication", async () => {
  const { coach, id } = await telemetryFixture();
  const now = Date.now(),
    ids = [];
  for (let i = 0; i < 4; i++)
    ids.push(await sample(id, "atlas", now, { sog_mps: i }));
  await sample(id, "atlas", now, { sog_mps: 0 }, ids[0]); // same stable ID, one document
  await sample(id, "atlas", now - 1, { sog_mps: 99 });
  let cursor,
    found = [];
  do {
    const page = await api(
      coach,
      "GET",
      `/sessions/${id}/samples?${rawRange("atlas", now, now, "&limit=1")}${cursor ? "&cursor=" + cursor : ""}`,
    );
    page.items.forEach((item) => validate("AtlasSample", item));
    found.push(...page.items.map((item) => item.sample_id));
    cursor = page.next_cursor;
  } while (cursor);
  assert.deepEqual(found, ids.sort());
  const page = await api(
    coach,
    "GET",
    `/sessions/${id}/samples?${rawRange("atlas", now, now, "&limit=1")}`,
  );
  await api(
    coach,
    "GET",
    `/sessions/${id}/samples?${rawRange("heart_rate", now, now, "&cursor=" + page.next_cursor)}`,
    undefined,
    422,
  );
  for (const q of [
    "stream=atlas&from=2026-12-12&to=2026-12-12",
    "stream=unknown&from=x&to=x",
    rawRange("atlas", now, now, "&limit=2001"),
    rawRange("atlas", now + 1, now),
  ])
    await api(coach, "GET", `/sessions/${id}/samples?${q}`, undefined, 422);
  const precise = await sample(id, "atlas", now, { sog_mps: 7 });
  const seconds = Math.floor(now / 1000);
  await db
    .doc(`sessions/${id}/atlas_samples/${precise}`)
    .update({ received_at: new Timestamp(seconds, 1000) });
  const instant = new Date(seconds * 1000)
    .toISOString()
    .replace(".000Z", ".000001Z");
  const exact = await api(
    coach,
    "GET",
    `/sessions/${id}/samples?stream=atlas&from=${instant}&to=${instant}`,
  );
  assert.equal(exact.items.length, 1);
  assert.equal(exact.items[0].received_at, instant);
  const exactChart = await api(
    coach,
    "GET",
    `/sessions/${id}/series?metric=speed&from=${instant}&to=${instant}`,
  );
  assert.equal(exactChart.buckets.length, 1);
  assert.equal(exactChart.buckets[0].min.value, 7);
});

test("series preserve extrema and missing/gap markers, recover late samples and remain bounded", async () => {
  const { coach, id } = await telemetryFixture();
  const start = Date.now() - 60000;
  await sample(id, "atlas", start, { sog_mps: 0 });
  await sample(id, "atlas", start + 100, { sog_mps: 100 });
  await sample(id, "atlas", start + 200, { sog_mps: null });
  await sample(id, "atlas", start + 300, { sog_mps: 2 });
  await sample(id, "atlas", start + 50000, { sog_mps: 3 });
  const path = `/sessions/${id}/series?metric=speed&from=${new Date(start).toISOString()}&to=${new Date(start + 60000).toISOString()}&max_points=24`;
  let series = await api(coach, "GET", path);
  assert.equal(series.aggregation, "min_max_first_last");
  assert.equal(series.unit, "mps");
  assert.equal(series.buckets.length, 6);
  assert.equal(series.buckets[0].min.value, 0);
  assert.equal(series.buckets[0].max.value, 100);
  assert.equal(series.buckets[0].has_gap, true);
  assert.ok(series.buckets.some((b) => b.count === 0));
  await sample(id, "atlas", start + 1000, { sog_mps: 120 }); // uploaded late in event time
  series = await api(coach, "GET", path);
  assert.equal(series.buckets[0].max.value, 120);
  assert.equal(series.scanned_samples, 6);
  await api(
    coach,
    "GET",
    path.replace("metric=speed", "metric=not-a-metric"),
    undefined,
    422,
  );
  await api(
    coach,
    "GET",
    path.replace("max_points=24", "max_points=1201"),
    undefined,
    422,
  );
  const single = await api(
    coach,
    "GET",
    `/sessions/${id}/series?metric=speed&from=${new Date(start).toISOString()}&to=${new Date(start).toISOString()}`,
  );
  assert.equal(single.buckets.length, 1);
  assert.equal(single.buckets[0].min.value, 0);
});

test("telemetry authorization rejects private multi-session requests atomically and all surfer live access", async () => {
  const { coach, owner, id } = await telemetryFixture();
  const outsider = await account(),
    privateId = await seedSession(outsider);
  await sample(id, "atlas", Date.now(), { sog_mps: 10 });
  for (const user of [owner, outsider]) {
    await api(user, "GET", `/live/snapshot?session_ids=${id}`, undefined, 403);
    await api(user, "GET", `/live/events?session_ids=${id}`, undefined, 403);
    await api(user, "GET", `/sessions/${id}/latest`, undefined, 403);
  }
  await api(
    coach,
    "GET",
    `/live/snapshot?session_ids=${id},${privateId}`,
    undefined,
    404,
  );
  await api(
    coach,
    "GET",
    `/live/events?session_ids=${id},${privateId}`,
    undefined,
    404,
  );
  await api(
    coach,
    "GET",
    `/live/snapshot?session_ids=${id},${id}`,
    undefined,
    422,
  );
  const second = await seedSession(owner);
  const four = [id];
  for (let i = 0; i < 3; i++) {
    const surfer = await account();
    await approve(
      coach,
      surfer,
      (await api(coach, "GET", "/groups")).items[0].group.group_id,
    );
    four.push(await seedSession(surfer));
  }
  const all = await api(
    coach,
    "GET",
    `/live/snapshot?session_ids=${four.join(",")}`,
  );
  assert.equal(all.items.length, 4);
  for (const item of all.items) validate("LatestSnapshot", item.latest);
  await api(
    coach,
    "GET",
    `/live/snapshot?session_ids=${[...four, second].join(",")}`,
    undefined,
    422,
  );
  await api(
    coach,
    "GET",
    `/live/snapshot?session_ids=${id},${second}`,
    undefined,
    422,
  );
  const range = rawRange("atlas", Date.now() - 60000, Date.now());
  await api(owner, "GET", `/sessions/${id}/samples?${range}`, undefined, 404);
  await db.doc(`sessions/${id}`).update({ ended_at: Timestamp.now() });
  assert.equal(
    (await api(owner, "GET", `/sessions/${id}/samples?${range}`)).items.length,
    1,
  );
  await api(coach, "GET", `/sessions/${id}/latest`, undefined, 409);
  const snapshot = await api(coach, "GET", `/live/snapshot?session_ids=${id}`);
  assert.equal(snapshot.items[0].latest, null);
  await api(
    outsider,
    "GET",
    `/sessions/${id}/samples?${range}`,
    undefined,
    404,
  );
});

test("live SSE reauthorizes deliveries and reconnect snapshots backfill missed/late data", async () => {
  const { coach, owner, created, id } = await telemetryFixture();
  const response = await fetch(
    `http://127.0.0.1:5150/api/v1/live/events?session_ids=${id}`,
    {
      headers: {
        Authorization: `Bearer ${coach.token}`,
        "Last-Event-ID": "missed-notification",
      },
    },
  );
  assert.equal(response.status, 200);
  const reader = response.body.getReader();
  const message = await event(reader, "sync_required");
  assert.ok(!message.includes("sog_mps"));
  await reader.cancel();
  const now = Date.now();
  const newer = await sample(id, "atlas", now, { sog_mps: 4 });
  await sample(id, "atlas", now - 10000, { sog_mps: 20 });
  const snapshot = await api(coach, "GET", `/live/snapshot?session_ids=${id}`);
  assert.equal(snapshot.items[0].latest.metrics.speed.sample_id, newer);
  const raw = await api(
    coach,
    "GET",
    `/sessions/${id}/samples?${rawRange("atlas", now - 15000, now)}`,
  );
  assert.equal(raw.items.length, 2);
  const reconnect = await fetch(`${base}/live/events?session_ids=${id}`, {
    headers: { Authorization: `Bearer ${coach.token}` },
  });
  const live = reconnect.body.getReader();
  await event(live, "sync_required");
  await db.doc(`sessions/${id}`).update({ ended_at: Timestamp.now() });
  await event(live, "session_ended");
  const membership = await db
    .doc(`relations/${created.group_id}_${owner.user.user_id}`)
    .get();
  await api(
    coach,
    "PATCH",
    `/groups/${created.group_id}/members/${owner.user.user_id}`,
    { action: "remove", expected_revision: membership.get("revision") },
  );
  const revoked = await event(live, "access_revoked");
  assert.ok(!revoked.includes("sample_id"));
  await live.cancel();
  await api(coach, "GET", `/live/snapshot?session_ids=${id}`, undefined, 404);
  await eventually(
    async () =>
      (
        await db
          .doc(`membership_cleanup/${created.group_id}_${owner.user.user_id}`)
          .get()
      ).get("status") === "done",
  );
});

test("every role saves private permitted layouts, with catalog defaults and stable revisions", async () => {
  for (const role of ["coach", "surfer", "admin"]) {
    const user = await account(role === "admin" ? "coach" : role);
    if (role === "admin") {
      await provisionAdmin(project, user.uid, "Synthetic admin");
      await signInAgain(user);
    }
    const context =
      role === "admin"
        ? "admin_logs_live"
        : role === "coach"
          ? "telemetry_live_multi"
          : "telemetry_history_single";
    const original = await api(user, "GET", `/layouts/${context}`);
    assert.equal(original.revision, 0);
    assert.equal(original.document.widgets.length, role === "admin" ? 2 : 7);
    assert.equal(
      Object.hasOwn(original.catalog.types, "log_table"),
      role === "admin",
    );
    assert.ok(
      !original.document.widgets.some(
        (widget) => widget.type === "map_placeholder",
      ),
    );
    validate("LayoutDocument", original.document);
    const saved = await api(user, "PUT", `/layouts/${context}`, {
      expected_revision: 0,
      document: original.document,
    });
    assert.equal(saved.revision, 1);
    const other = await account(role === "admin" ? "coach" : role);
    const otherContext =
      role === "admin" ? "telemetry_history_single" : context;
    assert.equal(
      (await api(other, "GET", `/layouts/${otherContext}`)).revision,
      0,
    );
    await signInAgain(user);
    assert.deepEqual(
      (await api(user, "GET", `/layouts/${context}`)).document,
      original.document,
    );
    const reset = await api(user, "POST", `/layouts/${context}/reset`, {
      expected_revision: 1,
    });
    assert.equal(reset.revision, 2);
    assert.equal(reset.layout_id, saved.layout_id);
    await api(
      user,
      "PUT",
      `/layouts/${context}`,
      { expected_revision: 0, document: original.document },
      409,
    );
    if (role !== "admin")
      await api(
        user,
        "PUT",
        "/layouts/admin_logs_live",
        { expected_revision: 0, document: original.document },
        403,
      );
    if (role === "surfer")
      await api(
        user,
        "PUT",
        "/layouts/telemetry_live_single",
        { expected_revision: 0, document: original.document },
        403,
      );
  }
});

test("layout writes reject overlaps, foreign bindings, invalid widgets, units, sizes and excess content atomically", async () => {
  const coach = await account("coach");
  const context = "telemetry_live_single",
    path = `/layouts/${context}`;
  const original = await api(coach, "GET", path);
  const clone = () => structuredClone(original.document);
  const invalid = [];
  let doc = clone();
  doc.widgets[0].settings.source = randomUUID();
  invalid.push(doc);
  doc = clone();
  doc.widgets[0].settings.source = "https://example.test/api";
  invalid.push(doc);
  doc = clone();
  doc.widgets[0].settings.metric = "not-a-metric";
  invalid.push(doc);
  doc = clone();
  doc.widgets[1].settings.unit = "kmh";
  invalid.push(doc);
  doc = clone();
  doc.widgets[0].settings.precision = 4;
  invalid.push(doc);
  doc = clone();
  doc.widgets[0].settings.api_url = "https://example.test";
  invalid.push(doc);
  doc = clone();
  doc.widgets[0].settings.title = " ";
  invalid.push(doc);
  doc = clone();
  doc.widgets[0].type = "html";
  invalid.push(doc);
  doc = clone();
  doc.widgets[1].widget_id = doc.widgets[0].widget_id;
  invalid.push(doc);
  doc = clone();
  doc.arrangements.wide[1].x = 0;
  invalid.push(doc);
  doc = clone();
  doc.arrangements.medium[0].w = 9;
  invalid.push(doc);
  doc = clone();
  doc.arrangements.narrow[0].h = 1;
  invalid.push(doc);
  doc = clone();
  doc.arrangements.wide[0].y = 200;
  invalid.push(doc);
  doc = clone();
  doc.arrangements.wide.pop();
  invalid.push(doc);
  doc = clone();
  doc.arrangements.wide[0].widget_id = "unknown";
  invalid.push(doc);
  doc = clone();
  doc.widgets = Array.from({ length: 21 }, (_, i) => ({
    ...doc.widgets[0],
    widget_id: `test-${i}`,
  }));
  invalid.push(doc);
  const logs = await account("coach");
  await provisionAdmin(project, logs.uid, "Synthetic logs admin");
  await signInAgain(logs);
  const logDoc = (await api(logs, "GET", "/layouts/admin_logs_live")).document;
  invalid.push(logDoc);
  for (const document of invalid)
    await api(coach, "PUT", path, { expected_revision: 0, document }, 422);
  await api(
    coach,
    "PUT",
    path,
    { expected_revision: 0, document: clone(), user_id: randomUUID() },
    422,
  );
  assert.equal((await api(coach, "GET", path)).revision, 0);
  assert.equal(
    (await db.doc(`users/${coach.user.user_id}/layouts/${context}`).get())
      .exists,
    false,
  );
});

test("concurrent layout saves cannot silently overwrite drafts; an empty saved layout remains empty", async () => {
  const user = await account(),
    context = "telemetry_history_multi",
    path = `/layouts/${context}`;
  const initial = await api(user, "GET", path);
  const responses = await Promise.all(
    ["Draft A", "Draft B"].map((title) =>
      fetch(base + path, {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${user.token}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          expected_revision: 0,
          document: {
            ...initial.document,
            widgets: initial.document.widgets.map((w, i) =>
              i === 0 ? { ...w, settings: { ...w.settings, title } } : w,
            ),
          },
        }),
      }),
    ),
  );
  assert.deepEqual(responses.map((result) => result.status).sort(), [200, 409]);
  const saved = await api(user, "GET", path);
  assert.equal(saved.revision, 1);
  const empty = {
    schema_version: 1,
    widgets: [],
    arrangements: { wide: [], medium: [], narrow: [] },
  };
  await api(user, "PUT", path, { expected_revision: 1, document: empty });
  assert.deepEqual((await api(user, "GET", path)).document, empty);
});

test("new-layout defaults follow preferences without replacing explicit saved widget settings", async () => {
  const user = await account("coach");
  const initial = await api(user, "GET", "/settings");
  await api(user, "PATCH", "/settings", {
    expected_revision: 0,
    data_preferences: {
      ...initial.settings.data_preferences,
      recent_window_minutes: 15,
      default_metrics: ["heart_rate"],
      precision_by_metric: { speed: 3 },
    },
  });
  const path = "/layouts/telemetry_live_single",
    layout = await api(user, "GET", path);
  assert.equal(
    layout.document.widgets.find((w) => w.type === "time_chart").settings
      .window_minutes,
    15,
  );
  assert.deepEqual(
    layout.document.widgets.find((w) => w.type === "values_table").settings
      .metrics,
    ["heart_rate"],
  );
  assert.equal(layout.document.widgets[0].settings.precision, 3);
  layout.document.widgets[0].settings.unit = "knt";
  await api(user, "PUT", path, {
    expected_revision: 0,
    document: layout.document,
  });
  await api(user, "PATCH", "/settings", {
    expected_revision: 1,
    data_preferences: {
      ...initial.settings.data_preferences,
      recent_window_minutes: 1,
    },
  });
  const reread = await api(user, "GET", path);
  assert.equal(reread.document.widgets[0].settings.unit, "knt");
  assert.equal(
    reread.document.widgets.find((w) => w.type === "time_chart").settings
      .window_minutes,
    15,
  );
  assert.equal(
    reread.defaults.widgets.find((w) => w.type === "time_chart").settings
      .window_minutes,
    1,
  );
});

test("all permitted telemetry widget types, including the empty Map, survive database persistence", async () => {
  const user = await account("coach"),
    path = "/layouts/telemetry_live_single";
  const initial = await api(user, "GET", path),
    catalog = initial.catalog;
  const widgets = Object.entries(catalog.types).map(([type, definition]) => ({
    widget_id: `synthetic-${type}`,
    type,
    settings: structuredClone(definition.settings),
  }));
  const arrangements = {};
  for (const [size, breakpoint] of Object.entries(catalog.breakpoints)) {
    let y = 0;
    arrangements[size] = widgets.map((widget) => {
      const type = catalog.types[widget.type],
        cell = {
          widget_id: widget.widget_id,
          x: 0,
          y,
          w: Math.min(type.default_w, breakpoint.columns),
          h: type.default_h,
        };
      y += type.default_h;
      return cell;
    });
  }
  const document = { schema_version: 1, widgets, arrangements };
  const saved = await api(user, "PUT", path, {
    expected_revision: 0,
    document,
  });
  assert.deepEqual((await api(user, "GET", path)).document, document);
  assert.equal(
    saved.document.widgets.find((widget) => widget.type === "map_placeholder")
      .settings.title,
    "Map",
  );
  assert.equal(
    saved.document.widgets.find((widget) => widget.type === "motion_values")
      .settings.source,
    "focus",
  );
});

const historyAt = Date.UTC(2026, 11, 12, 23, 59, 0);
const iso = (offset) => new Date(historyAt + offset).toISOString();
async function endedFixture() {
  const fixture = await telemetryFixture();
  await db.doc(`sessions/${fixture.id}`).update({
    started_at: Timestamp.fromMillis(historyAt),
    ended_at: Timestamp.fromMillis(historyAt + 120000),
  });
  return fixture;
}
const historyQuery = (ids, offset) =>
  `session_ids=${ids.join(",")}${offset === undefined ? "" : `&at=${iso(offset)}`}`;

test("history snapshots enforce full-date positive overlap across all surfers", async () => {
  const { coach, created, id } = await endedFixture();
  const other = await account(),
    third = await account();
  await approve(coach, other, created.group_id);
  await approve(coach, third, created.group_id);
  const second = await seedSession(other, true),
    last = await seedSession(third, true);
  await db.doc(`sessions/${second}`).update({
    started_at: Timestamp.fromMillis(historyAt + 20000),
    ended_at: Timestamp.fromMillis(historyAt + 90000),
  });
  await db.doc(`sessions/${last}`).update({
    started_at: Timestamp.fromMillis(historyAt + 60000),
    ended_at: Timestamp.fromMillis(historyAt + 180000),
  });
  const path = `/history/snapshot?${historyQuery([id, second, last])}`;
  const result = await api(coach, "GET", path);
  assert.equal(result.common_start, iso(60000));
  assert.equal(result.common_end, iso(90000));
  assert.equal(result.as_of, iso(60000));
  assert.equal(result.items.length, 3);
  await db
    .doc(`sessions/${last}`)
    .update({ started_at: Timestamp.fromMillis(historyAt + 90000) });
  assert.equal(
    (await api(coach, "GET", path, undefined, 422)).code,
    "NO_COMMON_RANGE",
  );
  await db.doc(`sessions/${last}`).update({
    started_at: Timestamp.fromMillis(historyAt + 86400000),
    ended_at: Timestamp.fromMillis(historyAt + 86460000),
  });
  await api(coach, "GET", path, undefined, 422);
});

test("history preserves null, zero, deterministic ties and endpoint samples without future fill", async () => {
  const { owner, id } = await endedFixture();
  const low = "00000000-0000-4000-8000-000000000001",
    high = "00000000-0000-4000-8000-000000000002";
  await sample(id, "atlas", historyAt + 1000, { sog_mps: 3 });
  await sample(id, "atlas", historyAt + 2000, { sog_mps: 8 }, low);
  await sample(id, "atlas", historyAt + 2000, { sog_mps: 0 }, high);
  await sample(id, "atlas", historyAt + 3000, { sog_mps: null });
  await sample(id, "atlas", historyAt + 120000, { sog_mps: 7 });
  const get = async (offset) =>
    (await api(owner, "GET", `/history/snapshot?${historyQuery([id], offset)}`))
      .items[0].latest;
  assert.equal((await get(0)).metrics.speed.sample_id, null);
  const tie = await get(2000);
  assert.equal(tie.metrics.speed.value, 0);
  assert.equal(tie.metrics.speed.sample_id, high);
  assert.equal((await get(3000)).metrics.speed.availability, "missing");
  assert.equal((await get(18000)).metrics.speed.availability, "missing");
  assert.equal((await get(18001)).metrics.speed.availability, "stale");
  assert.equal((await get(120000)).metrics.speed.value, 7);
  await api(
    owner,
    "GET",
    `/history/snapshot?${historyQuery([id], 120001)}`,
    undefined,
    422,
  );
  await api(
    owner,
    "GET",
    `/history/snapshot?${historyQuery([id], -1)}`,
    undefined,
    422,
  );
});

test("history age is per stream and raw motion timestamps survive playback", async () => {
  const { owner, id } = await endedFixture();
  await sample(id, "atlas", historyAt, { sog_mps: 9 });
  await sample(id, "heart_rate", historyAt + 16000, { bpm: 100 });
  await sample(id, "motion", historyAt + 17000, {
    acc: { x: 0, y: 1, z: 2 },
    source_timestamp_ns: "9007199254740993",
    source_clock: "synthetic",
  });
  const result = await api(
    owner,
    "GET",
    `/history/snapshot?${historyQuery([id], 18000)}`,
  );
  validate("HistorySnapshot", result);
  const data = result.items[0].latest;
  assert.equal(data.metrics.speed.value, null);
  assert.equal(data.metrics.speed.availability, "stale");
  assert.equal(data.metrics.heart_rate.value, 100);
  assert.equal(data.metrics.acc_x.value, 0);
  assert.equal(data.streams.motion.source_timestamp_ns, "9007199254740993");
  assert.equal(data.streams.heart_rate.age_ms, 2000);
});

test("history queries reject open recordings, duplicate surfers, malformed inputs and private sets", async () => {
  const { owner, coach, id } = await endedFixture();
  const privateOwner = await account(),
    privateId = await seedSession(privateOwner, true);
  await api(
    coach,
    "GET",
    `/history/snapshot?${historyQuery([id, privateId])}`,
    undefined,
    404,
  );
  const open = await seedSession(owner);
  await api(
    owner,
    "GET",
    `/history/snapshot?${historyQuery([open])}`,
    undefined,
    404,
  );
  const duplicate = await seedSession(owner, true);
  await api(
    owner,
    "GET",
    `/history/snapshot?${historyQuery([id, duplicate])}`,
    undefined,
    422,
  );
  for (const query of [
    "session_ids=bad",
    `${historyQuery([id])}&at=bad`,
    `${historyQuery([id])}&unknown=true`,
    historyQuery([id, id]),
  ])
    await api(owner, "GET", `/history/snapshot?${query}`, undefined, 422);
  await api(
    null,
    "GET",
    `/history/snapshot?${historyQuery([id])}`,
    undefined,
    401,
  );
});

test("ended recordings accept later buffered data into refreshed playback and charts", async () => {
  const { owner, id } = await endedFixture();
  const path = `/history/snapshot?${historyQuery([id], 10000)}`;
  assert.equal(
    (await api(owner, "GET", path)).items[0].latest.metrics.speed.value,
    null,
  );
  await sample(id, "atlas", historyAt + 8000, { sog_mps: 4 });
  assert.equal(
    (await api(owner, "GET", path)).items[0].latest.metrics.speed.value,
    4,
  );
  await sample(id, "atlas", historyAt + 2000, { sog_mps: 99 });
  assert.equal(
    (await api(owner, "GET", path)).items[0].latest.metrics.speed.value,
    4,
  );
  const chart = await api(
    owner,
    "GET",
    `/sessions/${id}/series?metric=speed&from=${iso(0)}&to=${iso(120000)}`,
  );
  assert.equal(chart.scanned_samples, 2);
});

test("sample stepping uses Atlas then HR then motion, groups equal-time ties and stops at endpoints", async () => {
  const { owner, id } = await endedFixture();
  const step = (offset, direction = "next", extra = "") =>
    api(
      owner,
      "GET",
      `/history/step?${historyQuery([id], offset)}&focus=${id}&direction=${direction}${extra}`,
    );
  const empty = await step(0);
  validate("HistoryStepResult", empty);
  assert.equal(empty.moved, false);
  await sample(id, "motion", historyAt + 1000);
  assert.equal((await step(0)).stream, "motion");
  await sample(id, "heart_rate", historyAt + 2000);
  assert.equal((await step(0)).stream, "heart_rate");
  await sample(id, "atlas", historyAt + 3000);
  await sample(id, "atlas", historyAt + 3000);
  await sample(id, "atlas", historyAt + 5000);
  assert.equal((await step(0)).at, iso(3000));
  assert.equal((await step(3000)).at, iso(5000));
  assert.equal((await step(5000)).moved, false);
  assert.equal((await step(5000, "previous")).at, iso(3000));
  assert.equal((await step(3000, "previous")).moved, false);
  await api(
    owner,
    "GET",
    `/history/step?${historyQuery([id], 0)}&focus=${randomUUID()}&direction=next`,
    undefined,
    422,
  );
});

test("shared surfer history is reauthorized on REST and every live invalidation", async () => {
  const { coach, owner, created, id } = await endedFixture();
  const peer = await account();
  await approve(coach, peer, created.group_id);
  await db
    .doc(`sessions/${id}/group_access/${created.group_id}`)
    .set({ group_id: created.group_id });
  await api(peer, "GET", `/history/snapshot?${historyQuery([id])}`);
  const response = await fetch(`${base}/history/events?${historyQuery([id])}`, {
    headers: { Authorization: `Bearer ${peer.token}` },
  });
  assert.equal(response.status, 200);
  const reader = response.body.getReader();
  try {
    await event(reader, "sync_required");
    await db.doc(`sessions/${id}/group_access/${created.group_id}`).delete();
    await event(reader, "access_revoked");
    await api(
      peer,
      "GET",
      `/history/snapshot?${historyQuery([id])}`,
      undefined,
      404,
    );
    await api(
      peer,
      "GET",
      `/history/step?${historyQuery([id], 0)}&focus=${id}&direction=next`,
      undefined,
      404,
    );
    await api(owner, "GET", `/history/snapshot?${historyQuery([id])}`);
  } finally {
    await reader.cancel();
  }
});

test("history manifests authorize the complete selection and expose versions without sample values", async () => {
  const { owner, coach, id } = await endedFixture();
  await sample(id, "atlas", historyAt, { sog_mps: 4 });
  const path = `/history/manifest?session_ids=${id}`;
  const first = await api(owner, "GET", path);
  validate("HistoryManifest", first);
  assert.equal(first.items[0].metadata.session.session_id, id);
  assert.equal(first.items[0].latest, undefined);
  assert.equal(first.metrics.speed.field, "sog_mps");
  await api(coach, "GET", path);
  await db.doc(`sessions/${id}`).update({ last_received_at: Timestamp.now() });
  const updated = await api(owner, "GET", path);
  assert.notEqual(updated.items[0].data_version, first.items[0].data_version);
  assert.equal(
    (await api(owner, "GET", path)).items[0].data_version,
    updated.items[0].data_version,
  );
  const privateOwner = await account(),
    privateId = await seedSession(privateOwner, true);
  await api(
    coach,
    "GET",
    `/history/manifest?session_ids=${id},${privateId}`,
    undefined,
    404,
  );
  await api(null, "GET", path, undefined, 401);
});
test("history manifest and raw batch pages revoke shared access together", async () => {
  const { coach, owner, created, id } = await endedFixture();
  const peer = await account();
  await approve(coach, peer, created.group_id);
  await db
    .doc(`sessions/${id}/group_access/${created.group_id}`)
    .set({ group_id: created.group_id });
  await api(peer, "GET", `/history/manifest?session_ids=${id}`);
  await api(
    peer,
    "GET",
    `/sessions/${id}/samples?${rawRange("atlas", historyAt, historyAt + 120000)}`,
  );
  await db.doc(`sessions/${id}/group_access/${created.group_id}`).delete();
  await api(peer, "GET", `/history/manifest?session_ids=${id}`, undefined, 404);
  await api(
    peer,
    "GET",
    `/sessions/${id}/samples?${rawRange("atlas", historyAt, historyAt + 120000)}`,
    undefined,
    404,
  );
  await api(owner, "GET", `/history/manifest?session_ids=${id}`);
});

const { createSessionWithSharing, runSharingJob } = require("../lib/sharing");
const sharingPath = (id) => `/sessions/${id}/sharing`;
async function sharingFixture() {
  const coach = await account("coach"),
    owner = await account(),
    peer = await account();
  const g = await group(coach);
  await approve(coach, owner, g.group_id);
  await approve(coach, peer, g.group_id);
  return { coach, owner, peer, g, id: await seedSession(owner, true) };
}
async function startBulk(owner, group_ids) {
  const preview = await api(
    owner,
    "POST",
    "/sharing-defaults/apply-existing/preview",
    { group_ids },
  );
  const input = {
    group_ids,
    preview_token: preview.preview_token,
    idempotency_key: preview.idempotency_key,
  };
  const job = await api(
    owner,
    "POST",
    "/sharing-defaults/apply-existing",
    input,
  );
  return { preview, input, job };
}
async function finishBulk(owner, id) {
  let job;
  await eventually(async () => {
    job = await api(owner, "GET", `/sharing-jobs/${id}`);
    return ["completed", "blocked"].includes(job.status);
  });
  return job;
}
async function manualJob(owner, targets, group_ids = [], memberships = {}) {
  const id = randomUUID();
  await db.doc(`sharing_jobs/${id}`).set({
    job_id: id,
    user_id: owner.user.user_id,
    group_ids,
    groups: [],
    targets,
    memberships,
    status: "held",
    processed: 0,
    updated: 0,
    skipped: 0,
    session_count: targets.length,
    created_at: Timestamp.now(),
    updated_at: Timestamp.now(),
    message: null,
  });
  await db.doc(`sharing_jobs/${id}`).update({ status: "running" });
  return id;
}
test("sharing is owner-only; empty lists revoke peers while coach access stays independent", async () => {
  const { coach, owner, peer, g, id } = await sharingFixture();
  await api(peer, "GET", sharingPath(id), undefined, 404);
  await api(coach, "GET", sharingPath(id), undefined, 403);
  await api(owner, "PUT", sharingPath(id), {
    group_ids: [g.group_id],
    expected_revision: 0,
  });
  await api(peer, "GET", `/sessions/${id}`);
  await api(peer, "GET", `/live/snapshot?session_ids=${id}`, undefined, 403);
  await api(owner, "PUT", sharingPath(id), {
    group_ids: [],
    expected_revision: 1,
  });
  await api(peer, "GET", `/sessions/${id}`, undefined, 404);
  await api(coach, "GET", `/sessions/${id}`);
  const state = await api(owner, "GET", sharingPath(id));
  validate("SharingState", state);
  assert.deepEqual(state.group_ids, []);
});
test("open sessions support owner sharing management without exposing surfer telemetry", async () => {
  const { owner, peer, g } = await sharingFixture(),
    id = await seedSession(owner);
  await api(owner, "PUT", sharingPath(id), {
    group_ids: [g.group_id],
    expected_revision: 0,
  });
  assert.equal((await api(owner, "GET", sharingPath(id))).ended_at, null);
  const rows = await api(owner, "GET", "/sharing/sessions");
  assert.ok(rows.items.some((row) => row.session_id === id));
  await api(owner, "GET", `/sessions/${id}`, undefined, 404);
  await api(peer, "GET", `/sessions/${id}`, undefined, 404);
});
test("sharing writes validate membership, unique UUIDs and revisions; concurrent saves have one winner", async () => {
  const { owner, g, id } = await sharingFixture(),
    outside = await account("coach"),
    foreign = await group(outside);
  await api(
    owner,
    "PUT",
    sharingPath(id),
    { group_ids: [foreign.group_id], expected_revision: 0 },
    422,
  );
  await api(
    owner,
    "PUT",
    sharingPath(id),
    { group_ids: [g.group_id, g.group_id], expected_revision: 0 },
    422,
  );
  const replies = await Promise.all(
    [[], [g.group_id]].map((group_ids) =>
      fetch(base + sharingPath(id), {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${owner.token}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ group_ids, expected_revision: 0 }),
      }),
    ),
  );
  assert.deepEqual(replies.map((r) => r.status).sort(), [200, 409]);
  await api(
    owner,
    "PUT",
    sharingPath(id),
    { group_ids: [], expected_revision: 0 },
    409,
  );
});
test("creation initializes defaults atomically once and rejects conflicting retries without overwriting owner edits", async () => {
  const { owner, g } = await sharingFixture(),
    settings = await api(owner, "GET", "/sharing-defaults");
  await api(owner, "PUT", "/sharing-defaults", {
    group_ids: [g.group_id],
    expected_settings_revision: settings.settings_revision,
  });
  const input = {
    session_id: randomUUID(),
    user_id: owner.user.user_id,
    started_at: "2026-12-12T08:00:00.123456789Z",
  };
  await Promise.all([
    createSessionWithSharing(input),
    createSessionWithSharing(input),
  ]);
  assert.deepEqual(
    (await api(owner, "GET", sharingPath(input.session_id))).group_ids,
    [g.group_id],
  );
  await api(owner, "PUT", sharingPath(input.session_id), {
    group_ids: [],
    expected_revision: 0,
  });
  await api(owner, "PATCH", `/sessions/${input.session_id}`, {
    display_name: "Owner edit",
  });
  await db
    .doc(`sessions/${input.session_id}`)
    .update({ ended_at: Timestamp.now() });
  await createSessionWithSharing(input);
  const saved = (await db.doc(`sessions/${input.session_id}`).get()).data();
  assert.equal(saved.display_name, "Owner edit");
  assert.ok(saved.ended_at);
  assert.equal(saved.sharing_revision, 1);
  assert.deepEqual(
    (await api(owner, "GET", sharingPath(input.session_id))).group_ids,
    [],
  );
  await assert.rejects(
    createSessionWithSharing({ ...input, started_at: "2026-12-12T09:00:00Z" }),
    (e) => e.code === "SESSION_ID_CONFLICT",
  );
  await assert.rejects(
    createSessionWithSharing({
      ...input,
      started_at: "2026-12-12T08:00:00.123456788Z",
    }),
    (e) => e.code === "SESSION_ID_CONFLICT",
  );
  await api(owner, "POST", "/sessions", input, 404);
});
test("new defaults do not alter existing sessions; obsolete defaults are filtered and legacy sessions are not reinitialized", async () => {
  const { owner, g, id } = await sharingFixture(),
    settings = await api(owner, "GET", "/sharing-defaults");
  await api(owner, "PUT", "/sharing-defaults", {
    group_ids: [g.group_id],
    expected_settings_revision: settings.settings_revision,
  });
  assert.deepEqual((await api(owner, "GET", sharingPath(id))).group_ids, []);
  const old = (await db.doc(`sessions/${id}`).get()).data();
  await createSessionWithSharing({
    session_id: id,
    user_id: owner.user.user_id,
    started_at: old.started_at.toDate().toISOString(),
  });
  assert.deepEqual((await api(owner, "GET", sharingPath(id))).group_ids, []);
  await db
    .doc(`relations/${g.group_id}_${owner.user.user_id}`)
    .update({ membership_status: "removed" });
  const input = {
    session_id: randomUUID(),
    user_id: owner.user.user_id,
    started_at: "2026-12-12T08:00:00Z",
  };
  await createSessionWithSharing(input);
  assert.deepEqual(
    (await api(owner, "GET", sharingPath(input.session_id))).group_ids,
    [],
  );
});
test("bulk preview counts and names groups; jobs replace only completed targets and retries are idempotent", async () => {
  const { owner, peer, g, id } = await sharingFixture(),
    other = await seedSession(owner, true),
    open = await seedSession(owner);
  const { preview, input, job } = await startBulk(owner, [g.group_id]);
  validate("SharingPreview", preview);
  validate("SharingJob", job);
  assert.equal(preview.session_count, 2);
  assert.equal(preview.groups[0].group_name, g.group_name);
  const done = await finishBulk(owner, job.job_id);
  assert.equal(done.updated, 2);
  assert.equal(done.skipped, 0);
  for (const target of [id, other])
    assert.deepEqual((await api(owner, "GET", sharingPath(target))).group_ids, [
      g.group_id,
    ]);
  assert.deepEqual((await api(owner, "GET", sharingPath(open))).group_ids, []);
  assert.deepEqual(
    (await api(owner, "GET", "/sharing-defaults")).group_ids,
    [],
  );
  assert.equal(
    (await api(owner, "POST", "/sharing-defaults/apply-existing", input))
      .job_id,
    job.job_id,
  );
  assert.equal((await api(owner, "GET", sharingPath(id))).sharing_revision, 1);
  await api(
    owner,
    "POST",
    "/sharing-defaults/apply-existing",
    { ...input, group_ids: [] },
    409,
  );
  await api(peer, "GET", `/sharing-jobs/${job.job_id}`, undefined, 404);
  assert.equal(
    (await api(owner, "GET", "/sharing-jobs")).items[0].job_id,
    job.job_id,
  );
});
test("changed sharing and newly completed sessions invalidate a bulk confirmation", async () => {
  const { owner, id } = await sharingFixture();
  const preview = await api(
    owner,
    "POST",
    "/sharing-defaults/apply-existing/preview",
    { group_ids: [] },
  );
  await api(owner, "PUT", sharingPath(id), {
    group_ids: [],
    expected_revision: 0,
  });
  await api(
    owner,
    "POST",
    "/sharing-defaults/apply-existing",
    {
      group_ids: [],
      preview_token: preview.preview_token,
      idempotency_key: preview.idempotency_key,
    },
    409,
  );
  const next = await api(
    owner,
    "POST",
    "/sharing-defaults/apply-existing/preview",
    { group_ids: [] },
  );
  await seedSession(owner, true);
  await api(
    owner,
    "POST",
    "/sharing-defaults/apply-existing",
    {
      group_ids: [],
      preview_token: next.preview_token,
      idempotency_key: next.idempotency_key,
    },
    409,
  );
});
test("bulk workers skip newer edits, resume progress and do not reapply duplicate deliveries", async () => {
  const { owner, g, id } = await sharingFixture(),
    other = await seedSession(owner, true);
  const job = await manualJob(
    owner,
    [
      { session_id: id, revision: 0 },
      { session_id: other, revision: 0 },
    ],
    [g.group_id],
    { [g.group_id]: 2 },
  );
  await api(owner, "PUT", sharingPath(id), {
    group_ids: [],
    expected_revision: 0,
  });
  await Promise.all([runSharingJob(job), runSharingJob(job)]);
  await runSharingJob(job);
  const done = await api(owner, "GET", `/sharing-jobs/${job}`);
  assert.equal(done.updated, 1);
  assert.equal(done.skipped, 1);
  assert.equal(done.processed, 2);
  assert.equal((await api(owner, "GET", sharingPath(id))).sharing_revision, 1);
  assert.equal(
    (await api(owner, "GET", sharingPath(other))).sharing_revision,
    1,
  );
  const resume = await manualJob(owner, [
    { session_id: id, revision: 1 },
    { session_id: other, revision: 1 },
  ]);
  await db.doc(`sharing_jobs/${resume}`).update({ processed: 1, updated: 1 });
  await runSharingJob(resume);
  assert.equal((await api(owner, "GET", sharingPath(id))).sharing_revision, 1);
  assert.equal(
    (await api(owner, "GET", sharingPath(other))).sharing_revision,
    2,
  );
});
test("membership generation changes block delayed bulk requests, preventing rejoin resurrection", async () => {
  const { owner, g, id } = await sharingFixture(),
    job = await manualJob(
      owner,
      [{ session_id: id, revision: 0 }],
      [g.group_id],
      { [g.group_id]: 2 },
    );
  await db
    .doc(`relations/${g.group_id}_${owner.user.user_id}`)
    .update({ revision: 3 });
  await runSharingJob(job);
  assert.equal(
    (await api(owner, "GET", `/sharing-jobs/${job}`)).status,
    "blocked",
  );
  assert.deepEqual((await api(owner, "GET", sharingPath(id))).group_ids, []);
  await db
    .doc(`relations/${g.group_id}_${owner.user.user_id}`)
    .update({ membership_status: "removed" });
  await api(
    owner,
    "PUT",
    sharingPath(id),
    { group_ids: [g.group_id], expected_revision: 0 },
    422,
  );
});
test("bulk empty lists unshare all completed sessions and coach/admin role checks remain server-side", async () => {
  const { coach, owner, g, id } = await sharingFixture();
  await api(owner, "PUT", sharingPath(id), {
    group_ids: [g.group_id],
    expected_revision: 0,
  });
  const { job } = await startBulk(owner, []);
  await finishBulk(owner, job.job_id);
  assert.deepEqual((await api(owner, "GET", sharingPath(id))).group_ids, []);
  await api(
    coach,
    "POST",
    "/sharing-defaults/apply-existing/preview",
    { group_ids: [] },
    403,
  );
  await api(coach, "GET", "/sharing-jobs", undefined, 403);
});

test("zero-target bulk jobs complete without a worker and admins cannot manage surfer sharing", async () => {
  const owner = await account();
  const { job } = await startBulk(owner, []);
  validate("SharingJob", job);
  assert.equal(job.status, "completed");
  assert.equal(job.session_count, 0);
  assert.equal(job.targets, undefined);
  const admin = await account("coach");
  await provisionAdmin(project, admin.uid, "Synthetic Admin");
  await signInAgain(admin);
  await api(
    admin,
    "POST",
    "/sharing-defaults/apply-existing/preview",
    { group_ids: [] },
    403,
  );
  await api(admin, "GET", "/sharing/sessions", undefined, 403);
});
test("leaving a group cleans defaults and session grants; stale owner drafts cannot restore them", async () => {
  const { owner, g, id } = await sharingFixture();
  const settings = await api(owner, "GET", "/sharing-defaults");
  await api(owner, "PUT", "/sharing-defaults", {
    group_ids: [g.group_id],
    expected_settings_revision: settings.settings_revision,
  });
  const state = await api(owner, "PUT", sharingPath(id), {
    group_ids: [g.group_id],
    expected_revision: 0,
  });
  const membership = (
    await db.doc(`relations/${g.group_id}_${owner.user.user_id}`).get()
  ).data();
  await api(owner, "POST", `/groups/${g.group_id}/leave`, {
    expected_revision: membership.revision,
  });
  await eventually(
    async () =>
      !(await db.doc(`sessions/${id}/group_access/${g.group_id}`).get()).exists,
  );
  assert.deepEqual(
    (await api(owner, "GET", "/sharing-defaults")).group_ids,
    [],
  );
  await api(
    owner,
    "PUT",
    sharingPath(id),
    { group_ids: [g.group_id], expected_revision: state.sharing_revision },
    409,
  );
});

const { acceptLog } = require("../lib/logs");
async function logAdmin() {
  const user = await account("coach");
  await provisionAdmin(project, user.uid, "Synthetic log admin");
  await signInAgain(user);
  return user;
}
function logInput(fields = {}) {
  return {
    log_id: randomUUID(),
    session_id: null,
    occurred_at: "2026-12-12T08:00:00Z",
    producer_id: "synthetic-pi",
    component: "HUB",
    level: "INFO",
    event_code: "SYNTHETIC_EVENT",
    message: "Synthetic diagnostic",
    context: { input_mode: "synthetic" },
    stack_trace: null,
    ...fields,
  };
}
async function storedLog(at, fields = {}) {
  const input = logInput(fields);
  await db.doc(`system_logs/${input.log_id}`).set({
    ...input,
    occurred_at: Timestamp.fromDate(new Date(input.occurred_at)),
    uploaded_at: Timestamp.fromMillis(at),
  });
  return input.log_id;
}
const logPath = (query) =>
  `/logs?${new URLSearchParams(Object.fromEntries(Object.entries(query).filter(([, value]) => value !== undefined)))}`;
test("all log routes enforce admin authorization independently of session IDs", async () => {
  const id = await storedLog(Date.now());
  for (const user of [await account(), await account("coach")]) {
    for (const path of [
      "/logs/options",
      "/logs?mode=live",
      `/logs/${id}`,
      "/logs/events",
    ])
      await api(user, "GET", path, undefined, 403);
  }
  const admin = await logAdmin();
  const result = await api(admin, "GET", `/logs/${id}`);
  validate("SystemLog", result);
  assert.equal(result.session_id, null);
  const rows = await api(admin, "GET", "/logs?mode=live");
  validate("LogsPage", rows);
  assert.ok(rows.items.some((row) => row.log_id === id));
  await api(null, "GET", "/logs?mode=live", undefined, 401);
});
test("trusted log acceptance is retry-safe, normalizes unfamiliar enums and redacts credentials", async () => {
  const admin = await logAdmin(),
    input = logInput({
      level: "TRACE",
      component: "FUTURE_SENSOR",
      message: "Synthetic Bearer hidden-value",
      context: {
        password: "secret",
        nested: { access_token: "private" },
        safe: "ok",
      },
    });
  const first = await acceptLog(input),
    again = await acceptLog({
      ...input,
      context: {
        safe: "ok",
        nested: { access_token: "private" },
        password: "secret",
      },
    });
  assert.equal(first.uploaded_at.isEqual(again.uploaded_at), true);
  assert.equal(first.level, "UNKNOWN");
  assert.equal(first.component, "OTHER");
  assert.equal(first.context.original_level, "TRACE");
  assert.equal(first.context.original_component, "FUTURE_SENSOR");
  assert.equal(first.context.password, "[REDACTED]");
  assert.equal(first.context.nested.access_token, "[REDACTED]");
  assert.equal(first.message, "Synthetic Bearer [REDACTED]");
  await assert.rejects(
    acceptLog({ ...input, message: "Conflicting content" }),
    (error) => error.code === "LOG_ID_CONFLICT",
  );
  const read = await api(admin, "GET", `/logs/${input.log_id}`);
  validate("SystemLog", read);
  assert.equal(read._ingest_fingerprint, undefined);
  await api(admin, "POST", "/logs", input, 404); // No real upload endpoint.
});
test("live catch-up follows upload time and includes late occurred errors, no-session records and timestamp ties", async () => {
  const admin = await logAdmin(),
    now = Date.now();
  const original = "ffffffff-ffff-4fff-8fff-ffffffffffff";
  await storedLog(now, { log_id: original });
  const initial = await api(
    admin,
    "GET",
    logPath({ mode: "live", producer_id: "synthetic-pi" }),
  );
  const lower = "00000000-0000-4000-8000-000000000001";
  await storedLog(now, {
    log_id: lower,
    occurred_at: "2020-01-01T00:00:00Z",
    level: "ERROR",
  });
  const late = await storedLog(now + 1000, {
    occurred_at: "2021-01-01T00:00:00Z",
    level: "ERROR",
  });
  const result = await api(
    admin,
    "GET",
    logPath({
      mode: "catchup",
      producer_id: "synthetic-pi",
      since: initial.sync_cursor,
    }),
  );
  assert.ok(result.items.some((row) => row.log_id === lower));
  assert.ok(result.items.some((row) => row.log_id === late));
  assert.ok(result.items.every((row) => row.session_id === null));
  validate("LogsPage", result);
});
test("log cursors paginate exact native upload/ID boundaries, bind filters/accounts and keep catch-up finite", async () => {
  const admin = await logAdmin(),
    now = Date.now();
  for (let i = 1; i <= 6; i++)
    await storedLog(now, {
      log_id: `00000000-0000-4000-8000-${String(i).padStart(12, "0")}`,
    });
  const initial = await api(
    admin,
    "GET",
    logPath({ mode: "live", producer_id: "synthetic-pi", limit: "2" }),
  );
  assert.equal(initial.items.length, 2);
  assert.ok(initial.next_cursor);
  const next = await api(
    admin,
    "GET",
    logPath({
      mode: "live",
      producer_id: "synthetic-pi",
      limit: "2",
      cursor: initial.next_cursor,
    }),
  );
  assert.equal(next.items.length, 2);
  assert.notEqual(next.items[0].log_id, initial.items[0].log_id);
  await api(
    admin,
    "GET",
    logPath({
      mode: "live",
      producer_id: "different",
      cursor: initial.next_cursor,
    }),
    undefined,
    422,
  );
  const other = await logAdmin();
  await api(
    other,
    "GET",
    logPath({
      mode: "live",
      producer_id: "synthetic-pi",
      cursor: initial.next_cursor,
    }),
    undefined,
    422,
  );
  const first = await api(
    admin,
    "GET",
    logPath({
      mode: "catchup",
      producer_id: "synthetic-pi",
      since: initial.sync_cursor,
      limit: "2",
    }),
  );
  await storedLog(now + 1000);
  const tail = await api(
    admin,
    "GET",
    logPath({
      mode: "catchup",
      producer_id: "synthetic-pi",
      since: initial.sync_cursor,
      limit: "100",
      cursor: first.next_cursor,
    }),
  );
  assert.ok(
    tail.items.every((row) => row.uploaded_at === new Date(now).toISOString()),
  );
});
test("historical occurred/uploaded bases, message and exact producer/component/level/event/session filters combine", async () => {
  const admin = await logAdmin(),
    now = Date.now(),
    session = randomUUID();
  const id = await storedLog(now, {
    session_id: session,
    occurred_at: "2020-01-01T00:00:00Z",
    component: "UNFAMILIAR",
    level: "UNFAMILIAR",
    event_code: "BUFFERED",
    message: "Synthetic <script>alert(1)</script> Crash",
  });
  const f = {
    mode: "history",
    from: new Date(now - 1000).toISOString(),
    to: new Date(now + 1000).toISOString(),
    producer_id: "synthetic-pi",
    component: "OTHER",
    levels: "UNKNOWN",
    event_code: "BUFFERED",
    session_scope: "session",
    session_id: session,
    message: "crash",
  };
  assert.equal((await api(admin, "GET", logPath(f))).items.length, 0);
  const result = await api(
    admin,
    "GET",
    logPath({ ...f, time_basis: "uploaded_at" }),
  );
  assert.equal(result.items[0].log_id, id);
  assert.ok(result.items[0].message.includes("<script>"));
  assert.equal(
    (
      await api(
        admin,
        "GET",
        logPath({
          ...f,
          time_basis: "uploaded_at",
          session_scope: "none",
          session_id: undefined,
        }),
      )
    ).items.length,
    0,
  );
});
test("bounded scans continue through empty matching pages and all log levels can be cleared", async () => {
  const admin = await logAdmin(),
    now = Date.now(),
    writer = db.bulkWriter();
  const writes = [];
  for (let i = 0; i < 240; i++) {
    const row = logInput({ level: i === 0 ? "ERROR" : "INFO" });
    writes.push(
      writer.create(db.doc(`system_logs/${row.log_id}`), {
        ...row,
        occurred_at: Timestamp.fromMillis(now + i),
        uploaded_at: Timestamp.fromMillis(now + i),
      }),
    );
  }
  await Promise.all([writer.close(), ...writes]);
  const first = await api(
    admin,
    "GET",
    logPath({ mode: "live", producer_id: "synthetic-pi", levels: "ERROR" }),
  );
  assert.equal(first.items.length, 0);
  assert.ok(first.next_cursor);
  assert.equal(first.scanned, 200);
  const next = await api(
    admin,
    "GET",
    logPath({
      mode: "live",
      producer_id: "synthetic-pi",
      levels: "ERROR",
      cursor: first.next_cursor,
    }),
  );
  assert.equal(next.items.length, 1);
  const empty = await api(admin, "GET", logPath({ mode: "live", levels: "" }));
  assert.deepEqual(empty.items, []);
  assert.equal(empty.next_cursor, null);
});
test("invalid log queries and oversized inputs are rejected without weakening role restrictions", async () => {
  const admin = await logAdmin();
  for (const query of [
    { mode: "catchup" },
    { mode: "history" },
    { mode: "live", levels: "TRACE" },
    { mode: "live", limit: "101" },
    { mode: "live", component: "NEW" },
    { mode: "live", session_scope: "session" },
    { mode: "live", cursor: "bad" },
    {
      mode: "history",
      from: "2026-12-12T10:00:00Z",
      to: "2026-12-12T09:00:00Z",
    },
  ])
    await api(admin, "GET", logPath(query), undefined, 422);
  await assert.rejects(
    acceptLog(logInput({ context: { large: "x".repeat(33000) } })),
    (error) => error.code === "LOG_TOO_LARGE",
  );
});
test("admin log SSE reauthorizes every delivery and old tokens lose REST access after role revocation", async () => {
  const admin = await logAdmin();
  const response = await fetch(base + "/logs/events", {
    headers: { Authorization: `Bearer ${admin.token}` },
  });
  assert.equal(response.status, 200);
  const reader = response.body.getReader();
  try {
    await event(reader, "sync_required");
    await db.doc(`users/${admin.user.user_id}`).update({ user_type: "coach" });
    await event(reader, "access_revoked");
    await api(admin, "GET", "/logs?mode=live", undefined, 403);
  } finally {
    await reader.cancel();
  }
});

// Controller writes are a local prototype. All payloads/readings below are synthetic.
const offlineExchange = require("../../contracts/fixtures/controller-offline.json");
const controllerPath = (id, suffix = "") =>
  `/controller/sessions/${id}${suffix}`;
async function controllerStart(owner, started_at = "2026-12-13T08:00:00Z") {
  const body = { contract_version: 1, session_id: randomUUID(), started_at };
  const ack = await api(owner, "PUT", controllerPath(body.session_id), body);
  validate("controller/SessionAck", ack);
  return { id: body.session_id, body, ack };
}
const controllerEnd = (id, ended_at = "2026-12-13T08:01:00Z") => ({
  contract_version: 1,
  session_id: id,
  ended_at,
  reason: "user_stop",
});
function controllerBatch(
  id,
  stream = "atlas",
  received_at = "2026-12-13T08:00:10Z",
) {
  const template = offlineExchange.batches.find((row) => row.stream === stream);
  return {
    contract_version: 1,
    batch_id: randomUUID(),
    session_id: id,
    stream,
    samples: [
      {
        ...structuredClone(template.samples[0]),
        session_id: id,
        sample_id: randomUUID(),
        received_at,
      },
    ],
  };
}
const uploadBatch = (owner, body, status = 200) =>
  api(owner, "POST", controllerPath(body.session_id, "/samples"), body, status);

test("controller mutations stay gated while clock metadata remains public", () => {
  const local = {
    FUNCTIONS_EMULATOR: "true",
    GCLOUD_PROJECT: project,
    FIRESTORE_EMULATOR_HOST: "127.0.0.1:8180",
    FIREBASE_AUTH_EMULATOR_HOST: "127.0.0.1:9199",
  };
  assert.equal(controllerEmulatorEnabled(local), true);
  for (const change of [
    { FUNCTIONS_EMULATOR: undefined },
    { GCLOUD_PROJECT: "aerovision-iot" },
    { GCLOUD_PROJECT: "demo-unrelated" },
    { FIRESTORE_EMULATOR_HOST: "" },
    { FIREBASE_AUTH_EMULATOR_HOST: "" },
  ])
    assert.equal(controllerEmulatorEnabled({ ...local, ...change }), false);
  const previous = process.env.FUNCTIONS_EMULATOR;
  try {
    delete process.env.FUNCTIONS_EMULATOR;
    const app = require("../lib/app").createApp();
    const routes = app._router.stack.find((layer) => layer.name === "router")
      .handle.stack;
    const controllerRoutes = routes.filter((layer) =>
      layer.route?.path.startsWith("/controller/"),
    );
    assert.deepEqual(
      controllerRoutes.map((layer) => layer.route.path),
      ["/controller/time"],
    );
    assert.deepEqual(Object.keys(controllerRoutes[0].route.methods), ["get"]);
  } finally {
    if (previous === undefined) delete process.env.FUNCTIONS_EMULATOR;
    else process.env.FUNCTIONS_EMULATOR = previous;
  }
});

test("offline time quality is stored atomically, visible to the owner and immutable across retries", async () => {
  const owner = await account();
  const id = randomUUID();
  const body = {
    contract_version: 1,
    session_id: id,
    started_at: "2026-12-13T08:00:00Z",
    time_quality: "device_unverified",
  };
  const ack = await api(owner, "PUT", controllerPath(id), body);
  assert.deepEqual(await api(owner, "PUT", controllerPath(id), body), ack);
  await api(
    owner,
    "PUT",
    controllerPath(id),
    { ...body, time_quality: "network_calibrated" },
    409,
  );
  const invalidId = randomUUID();
  await api(
    owner,
    "PUT",
    controllerPath(invalidId),
    { ...body, session_id: invalidId, time_quality: "guessed" },
    422,
  );
  const batch = controllerBatch(id, "atlas", "2026-12-13T08:00:01Z");
  await uploadBatch(owner, batch);
  await uploadBatch(owner, batch);
  await api(owner, "PUT", controllerPath(id, "/end"), {
    contract_version: 1,
    session_id: id,
    ended_at: "2026-12-13T08:00:03Z",
    reason: "user_stop",
  });
  const view = await api(owner, "GET", `/sessions/${id}`);
  validate("SessionMetadata", view);
  assert.equal(view.session.time_quality, "device_unverified");
  assert.equal(
    Date.parse(view.session.started_at),
    Date.parse(body.started_at),
  );
  assert.equal(
    (await db.doc(`sessions/${id}`).get()).get("time_quality"),
    "device_unverified",
  );
  const { id: legacy } = await controllerStart(owner);
  assert.equal(
    (await db.doc(`sessions/${legacy}`).get()).get("time_quality"),
    "unknown",
  );
});

test("controller start/end/samples require verified surfer auth and isolate every owner's retries", async () => {
  const owner = await account(),
    other = await account(),
    coach = await account("coach"),
    unverified = await account("surfer", false),
    admin = await logAdmin();
  const { id, body } = await controllerStart(owner);
  const batch = controllerBatch(id),
    end = controllerEnd(id);
  for (const [method, path, input] of [
    ["PUT", controllerPath(id), body],
    ["PUT", controllerPath(id, "/end"), end],
    ["POST", controllerPath(id, "/samples"), batch],
  ]) {
    await api(null, method, path, input, 401);
    for (const denied of [coach, unverified, admin])
      await api(denied, method, path, input, 403);
    await api(other, method, path, input, 404);
  }
  assert.equal((await db.collection("controller_batches").get()).size, 0);
  assert.equal((await db.doc(`sessions/${id}`).get()).get("ended_at"), null);
});

test("controller creation retries preserve owner names/sharing and original acceptance times", async () => {
  const owner = await account(),
    coach = await account("coach"),
    g = await group(coach);
  await approve(coach, owner, g.group_id);
  const settings = await api(owner, "GET", "/sharing-defaults");
  await api(owner, "PUT", "/sharing-defaults", {
    group_ids: [g.group_id],
    expected_settings_revision: settings.settings_revision,
  });
  const { id, body, ack } = await controllerStart(owner);
  assert.deepEqual((await api(owner, "GET", sharingPath(id))).group_ids, [
    g.group_id,
  ]);
  await api(owner, "PUT", sharingPath(id), {
    group_ids: [],
    expected_revision: 0,
  });
  await api(owner, "PATCH", `/sessions/${id}`, {
    display_name: "Owner's chosen name",
  });
  const end = await api(
    owner,
    "PUT",
    controllerPath(id, "/end"),
    controllerEnd(id),
  );
  assert.deepEqual(
    await api(owner, "PUT", controllerPath(id), {
      ...body,
      started_at: "2026-12-13T10:00:00+02:00",
    }),
    ack,
  );
  assert.deepEqual(
    await api(owner, "PUT", controllerPath(id, "/end"), controllerEnd(id)),
    end,
  );
  const saved = (await db.doc(`sessions/${id}`).get()).data();
  assert.equal(saved.display_name, "Owner's chosen name");
  assert.equal(saved.sharing_revision, 1);
  assert.equal(
    saved.ended_at.toDate().toISOString(),
    "2026-12-13T08:01:00.000Z",
  );
  assert.deepEqual((await api(owner, "GET", sharingPath(id))).group_ids, []);
  await api(
    owner,
    "PUT",
    controllerPath(id),
    { ...body, started_at: "2026-12-13T08:00:01Z" },
    409,
  );
  await api(
    owner,
    "PUT",
    controllerPath(id, "/end"),
    { ...controllerEnd(id), reason: "process_interrupted" },
    409,
  );
});

test("offline exchange accepts all three buffered streams after end and remains readable in history", async () => {
  const owner = await account(),
    id = offlineExchange.start.session_id;
  const home = "http://127.0.0.1:5150/api/v1";
  const response = await fetch(home + controllerPath(id), {
    method: "PUT",
    headers: {
      Authorization: `Bearer ${owner.token}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify(offlineExchange.start),
  });
  assert.equal(response.status, 200);
  await api(owner, "PUT", controllerPath(id, "/end"), offlineExchange.end);
  const before = Date.now();
  for (const batch of offlineExchange.batches) {
    const ack = await uploadBatch(owner, batch);
    validate("controller/SampleBatchAck", ack);
    assert.deepEqual(
      ack.accepted_ids,
      batch.samples.map((row) => row.sample_id),
    );
    assert.deepEqual(ack.existing_ids, []);
    assert.ok(Date.parse(ack.accepted_at) >= before - 1000);
    const raw = await api(
      owner,
      "GET",
      `/sessions/${id}/samples?` +
        new URLSearchParams({
          stream: batch.stream,
          from: offlineExchange.start.started_at,
          to: offlineExchange.end.ended_at,
        }),
    );
    assert.equal(raw.items.length, 1);
    assert.equal(raw.items[0].sample_id, batch.samples[0].sample_id);
    assert.equal("fingerprint" in raw.items[0], false);
  }
  const manifest = await api(
    owner,
    "GET",
    `/history/manifest?session_ids=${id}`,
  );
  assert.equal(manifest.items.length, 1);
  const session = (await db.doc(`sessions/${id}`).get()).data();
  assert.equal(
    session.ended_at.toDate().toISOString(),
    "2026-12-13T08:01:00.000Z",
  );
  assert.ok(session.last_received_at.toMillis() >= before - 1000);
  assert.equal(
    (
      await db
        .doc(
          `sessions/${id}/atlas_samples/${offlineExchange.batches[0].samples[0].sample_id}`,
        )
        .get()
    ).get("sog_mps"),
    0,
  );
});

test("lost-response and concurrent batch retries return one durable receipt without refreshing old telemetry", async () => {
  const owner = await account(),
    { id } = await controllerStart(owner),
    batch = controllerBatch(id);
  const replies = await Promise.all([
    uploadBatch(owner, batch),
    uploadBatch(owner, batch),
  ]);
  assert.deepEqual(replies[0], replies[1]);
  assert.equal(
    (await db.collection(`sessions/${id}/atlas_samples`).get()).size,
    1,
  );
  const time = (await db.doc(`sessions/${id}`).get()).get("last_received_at");
  assert.deepEqual(await uploadBatch(owner, batch), replies[0]);
  const regroup = await uploadBatch(owner, {
    ...batch,
    batch_id: randomUUID(),
  });
  assert.deepEqual(regroup.accepted_ids, []);
  assert.deepEqual(regroup.existing_ids, replies[0].accepted_ids);
  assert.equal(
    (await db.doc(`sessions/${id}`).get())
      .get("last_received_at")
      .isEqual(time),
    true,
  );
  await uploadBatch(
    owner,
    { ...batch, samples: [{ ...batch.samples[0], sog_mps: 8 }] },
    409,
  );
});

test("a mixed existing/new batch commits atomically and conflicts never save its valid prefix", async () => {
  const owner = await account(),
    { id } = await controllerStart(owner),
    first = controllerBatch(id);
  await uploadBatch(owner, first);
  const second = controllerBatch(id);
  const mixed = { ...second, samples: [...first.samples, ...second.samples] };
  const ack = await uploadBatch(owner, mixed);
  assert.deepEqual(ack.accepted_ids, [second.samples[0].sample_id]);
  assert.deepEqual(ack.existing_ids, [first.samples[0].sample_id]);
  const third = controllerBatch(id);
  const invalid = {
    ...third,
    samples: [...third.samples, { ...first.samples[0], sog_mps: 9 }],
  };
  const time = (await db.doc(`sessions/${id}`).get()).get("last_received_at");
  await uploadBatch(owner, invalid, 409);
  assert.equal(
    (
      await db
        .doc(`sessions/${id}/atlas_samples/${third.samples[0].sample_id}`)
        .get()
    ).exists,
    false,
  );
  assert.equal(
    (await db.doc(`controller_samples/${third.samples[0].sample_id}`).get())
      .exists,
    false,
  );
  assert.equal(
    (await db.doc(`controller_batches/${third.batch_id}`).get()).exists,
    false,
  );
  assert.equal(
    (await db.doc(`sessions/${id}`).get())
      .get("last_received_at")
      .isEqual(time),
    true,
  );
});

test("native timestamp fingerprints distinguish nanosecond changes while equivalent UTC offsets retry", async () => {
  const owner = await account();
  const { id, body, ack } = await controllerStart(
    owner,
    "2026-12-13T08:00:00.000000001Z",
  );
  await api(
    owner,
    "PUT",
    controllerPath(id),
    { ...body, started_at: "2026-12-13T08:00:00.000000002Z" },
    409,
  );
  assert.deepEqual(
    await api(owner, "PUT", controllerPath(id), {
      ...body,
      started_at: "2026-12-13T10:00:00.000000001+02:00",
    }),
    ack,
  );
  const batch = controllerBatch(id, "atlas", "2026-12-13T08:00:00.000000002Z");
  const receipt = await uploadBatch(owner, batch);
  assert.deepEqual(
    await uploadBatch(owner, {
      ...batch,
      samples: [
        {
          ...batch.samples[0],
          received_at: "2026-12-13T10:00:00.000000002+02:00",
        },
      ],
    }),
    receipt,
  );
  await uploadBatch(
    owner,
    {
      ...batch,
      samples: [
        { ...batch.samples[0], received_at: "2026-12-13T08:00:00.000000003Z" },
      ],
    },
    409,
  );
  const end = controllerEnd(id, "2026-12-13T08:00:00.000000003Z");
  await api(owner, "PUT", controllerPath(id, "/end"), end);
  await api(
    owner,
    "PUT",
    controllerPath(id, "/end"),
    { ...end, ended_at: "2026-12-13T08:00:00.000000004Z" },
    409,
  );
  await uploadBatch(
    owner,
    controllerBatch(id, "atlas", "2026-12-13T08:00:00.000000004Z"),
    422,
  );
});

test("capture bounds include endpoints and reject early/late records or an end before accepted data", async () => {
  const owner = await account(),
    { id } = await controllerStart(owner);
  await uploadBatch(
    owner,
    controllerBatch(id, "atlas", "2026-12-13T07:59:59Z"),
    422,
  );
  await uploadBatch(
    owner,
    controllerBatch(id, "atlas", "2026-12-13T08:00:00Z"),
  );
  await uploadBatch(
    owner,
    controllerBatch(id, "atlas", "2026-12-13T08:00:30Z"),
  );
  await api(
    owner,
    "PUT",
    controllerPath(id, "/end"),
    controllerEnd(id, "2026-12-13T08:00:29Z"),
    422,
  );
  await api(owner, "PUT", controllerPath(id, "/end"), controllerEnd(id));
  await uploadBatch(
    owner,
    controllerBatch(id, "atlas", "2026-12-13T08:01:00Z"),
  );
  await uploadBatch(
    owner,
    controllerBatch(id, "atlas", "2026-12-13T08:01:01Z"),
    422,
  );
  const empty = await controllerStart(owner);
  await api(
    owner,
    "PUT",
    controllerPath(empty.id, "/end"),
    controllerEnd(empty.id, empty.body.started_at),
  );
});

test("sample/end transactions serialize races without accepting data beyond the final boundary", async () => {
  const owner = await account();
  for (let i = 0; i < 3; i++) {
    const { id } = await controllerStart(owner),
      batch = controllerBatch(id, "atlas", "2026-12-13T08:02:00Z");
    const request = (method, suffix, input) =>
      fetch(base + controllerPath(id, suffix), {
        method,
        headers: {
          Authorization: `Bearer ${owner.token}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify(input),
      });
    const [ended, uploaded] = await Promise.all([
      request("PUT", "/end", controllerEnd(id)),
      request("POST", "/samples", batch),
    ]);
    assert.deepEqual([ended.status, uploaded.status].sort(), [200, 422]);
    const saved = (await db.doc(`sessions/${id}`).get()).data();
    const row = await db
      .doc(`sessions/${id}/atlas_samples/${batch.samples[0].sample_id}`)
      .get();
    assert.equal(saved.ended_at !== null && row.exists, false);
  }
});

test("controller validation rejects mismatched IDs, duplicated IDs, unknown fields and oversized batches", async () => {
  const owner = await account(),
    { id, body } = await controllerStart(owner),
    batch = controllerBatch(id);
  await api(
    owner,
    "PUT",
    controllerPath(id),
    { ...body, user_id: owner.user.user_id },
    422,
  );
  await api(owner, "PUT", controllerPath(randomUUID()), body, 422);
  await uploadBatch(
    owner,
    { ...batch, samples: [...batch.samples, ...batch.samples] },
    422,
  );
  await uploadBatch(
    owner,
    { ...batch, samples: [{ ...batch.samples[0], session_id: randomUUID() }] },
    422,
  );
  await uploadBatch(owner, { ...batch, samples: [] }, 422);
  await uploadBatch(
    owner,
    {
      ...batch,
      samples: Array.from({ length: 51 }, () => ({
        ...batch.samples[0],
        sample_id: randomUUID(),
      })),
    },
    422,
  );
  await uploadBatch(
    owner,
    {
      ...batch,
      samples: [
        { ...batch.samples[0], received_at: "2026-12-13T08:00:10.1234567891Z" },
      ],
    },
    422,
  );
  const huge = controllerBatch(id, "motion");
  huge.samples[0].source_clock = "x".repeat(140000);
  await uploadBatch(owner, huge, 422);
  assert.equal((await db.collection("controller_batches").get()).size, 0);
  const largeSample = controllerBatch(id, "motion");
  largeSample.samples[0].source_clock = `synthetic-${"clock".repeat(100)}`;
  const full = {
    ...largeSample,
    samples: Array.from({ length: 50 }, () => ({
      ...largeSample.samples[0],
      sample_id: randomUUID(),
    })),
  };
  assert.ok(Buffer.byteLength(JSON.stringify(full)) > 16384);
  assert.equal((await uploadBatch(owner, full)).accepted_ids.length, 50);
});

test("sample IDs cannot be reused across recordings/streams and legacy recordings cannot be overwritten", async () => {
  const owner = await account(),
    first = await controllerStart(owner),
    second = await controllerStart(owner);
  const batch = controllerBatch(first.id);
  await uploadBatch(owner, batch);
  await uploadBatch(
    owner,
    {
      ...batch,
      batch_id: randomUUID(),
      session_id: second.id,
      samples: [{ ...batch.samples[0], session_id: second.id }],
    },
    409,
  );
  const hr = controllerBatch(first.id, "heart_rate");
  hr.samples[0].sample_id = batch.samples[0].sample_id;
  await uploadBatch(owner, hr, 409);
  const legacy = await seedSession(owner);
  await api(
    owner,
    "PUT",
    controllerPath(legacy),
    { ...first.body, session_id: legacy },
    409,
  );
  await api(
    owner,
    "PUT",
    controllerPath(legacy, "/end"),
    controllerEnd(legacy),
    409,
  );
  await uploadBatch(owner, controllerBatch(legacy), 409);
});

test("every controller retry rechecks account/role and private receipts deny direct Firestore access", async () => {
  const owner = await account(),
    { id, body } = await controllerStart(owner),
    batch = controllerBatch(id);
  await uploadBatch(owner, batch);
  const firestore = `http://127.0.0.1:8180/v1/projects/${project}/databases/(default)/documents/`;
  for (const path of [
    `controller_batches/${batch.batch_id}`,
    `controller_samples/${batch.samples[0].sample_id}`,
    `sessions/${id}/controller_state/recording`,
  ]) {
    const response = await fetch(firestore + path, {
      headers: { Authorization: `Bearer ${owner.token}` },
    });
    assert.equal(response.status, 403);
  }
  await db.doc(`users/${owner.user.user_id}`).update({ user_type: "coach" });
  await uploadBatch(owner, batch, 403);
  await api(owner, "PUT", controllerPath(id), body, 403);
  await api(owner, "PUT", controllerPath(id, "/end"), controllerEnd(id), 403);
  await db.doc(`users/${owner.user.user_id}`).update({ user_type: "surfer" });
  await auth.updateUser(owner.uid, { disabled: true });
  await uploadBatch(owner, batch, 401);
});

test("late new batches change history versions while identical and regrouped retries do not", async () => {
  const owner = await account(),
    { id } = await controllerStart(owner);
  await api(owner, "PUT", controllerPath(id, "/end"), controllerEnd(id));
  const manifest = async () =>
    (await api(owner, "GET", `/history/manifest?session_ids=${id}`)).items[0]
      .data_version;
  const before = await manifest(),
    batch = controllerBatch(id);
  await uploadBatch(owner, batch);
  const after = await manifest();
  assert.notEqual(after, before);
  await uploadBatch(owner, batch);
  assert.equal(await manifest(), after);
  await uploadBatch(owner, { ...batch, batch_id: randomUUID() });
  assert.equal(await manifest(), after);
});

test("global admin reads include ungrouped and other-group sessions, telemetry and fresh SSE revocation", async () => {
  const admin = await account("coach"),
    coach = await account("coach"),
    otherCoach = await account("coach");
  await provisionAdmin(project, admin.uid, "Global read admin");
  await signInAgain(admin);
  const grouped = await account(),
    ungrouped = await account(),
    outside = await account();
  const north = await group(coach, "North"),
    south = await group(otherCoach, "South");
  await approve(coach, grouped, north.group_id);
  await approve(otherCoach, outside, south.group_id);
  const live = await seedSession(ungrouped),
    ended = await seedSession(outside, true);
  await db
    .doc(`sessions/${ended}`)
    .update({ started_at: Timestamp.fromMillis(Date.now() - 60000) });
  await sample(live, "heart_rate", Date.now(), { bpm: 91 });
  const directory = await api(admin, "GET", "/session-groups?limit=1");
  assert.equal(directory.items.length, 1);
  assert.ok(directory.next_cursor);
  const next = await api(
    admin,
    "GET",
    "/session-groups?limit=1&cursor=" +
      encodeURIComponent(directory.next_cursor),
  );
  assert.equal(next.items.length, 1);
  assert.notEqual(directory.items[0].group_id, next.items[0].group_id);
  await api(coach, "GET", "/session-groups", undefined, 403);
  await api(null, "GET", "/session-groups", undefined, 401);
  const people = (await api(admin, "GET", "/surfers?mode=live")).items;
  assert.equal(people.length, 3);
  assert.deepEqual(
    people.find((x) => x.user.user_id === ungrouped.user.user_id)
      .matching_groups,
    [],
  );
  const filtered = (
    await api(admin, "GET", `/surfers?mode=live&group_id=${north.group_id}`)
  ).items;
  assert.deepEqual(
    filtered.map((x) => x.user.user_id),
    [grouped.user.user_id],
  );
  assert.equal(
    (await api(admin, "GET", `/sessions/${live}/latest`)).metrics.heart_rate
      .value,
    91,
  );
  await api(admin, "GET", `/history/manifest?session_ids=${ended}`);
  assert.ok(
    (await sessionPages(admin, "mode=history&limit=1")).some(
      (x) => x.session.session_id === ended,
    ),
  );
  await api(coach, "GET", `/sessions/${live}`, undefined, 404);
  await api(coach, "GET", `/sessions/${ended}`, undefined, 404);
  await api(ungrouped, "GET", `/sessions/${ended}`, undefined, 404);
  await api(
    admin,
    "PATCH",
    `/sessions/${ended}`,
    { display_name: "Admin read only" },
    404,
  );
  const response = await fetch(base + `/live/events?session_ids=${live}`, {
    headers: { Authorization: `Bearer ${admin.token}` },
  });
  assert.equal(response.status, 200);
  const reader = response.body.getReader();
  try {
    await event(reader, "sync_required");
    await db.doc(`users/${admin.user.user_id}`).update({ user_type: "coach" });
    await event(reader, "access_revoked");
    await api(admin, "GET", `/sessions/${live}`, undefined, 404);
    await api(admin, "GET", "/session-groups", undefined, 403);
  } finally {
    await reader.cancel();
  }
});

const captureStatus = (
  id,
  sequence,
  state = "paused",
  changed_at = "2026-12-13T08:00:05Z",
) => ({
  contract_version: 1,
  session_id: id,
  state_sequence: sequence,
  state,
  changed_at,
});
test("controller pause/resume reaches coach metadata without ending or refreshing telemetry", async () => {
  const owner = await account(),
    coach = await account("coach"),
    outsider = await account("coach");
  const g = await group(coach);
  await approve(coach, owner, g.group_id);
  const id = randomUUID(),
    start = {
      contract_version: 1,
      session_id: id,
      started_at: "2026-12-13T08:00:00Z",
      state_tracking: true,
    };
  await api(owner, "PUT", controllerPath(id), start);
  let view = await api(coach, "GET", `/sessions/${id}`);
  assert.equal(view.session.recording_state, "recording");
  const pause = captureStatus(id, 1),
    ack = await api(owner, "PUT", controllerPath(id, "/state"), pause);
  validate("controller/SessionStateAck", ack);
  const snapshot = await api(coach, "GET", `/live/snapshot?session_ids=${id}`);
  view = snapshot.items[0].metadata;
  validate("SessionMetadata", view);
  assert.equal(view.session.recording_state, "paused");
  assert.equal(view.session.ended_at, null);
  assert.equal(view.session.last_received_at, null);
  assert.ok(view.session.recording_state_uploaded_at);
  assert.deepEqual(
    await api(owner, "PUT", controllerPath(id, "/state"), pause),
    ack,
  );
  await api(
    owner,
    "PUT",
    controllerPath(id, "/state"),
    { ...pause, state: "recording" },
    409,
  );
  await uploadBatch(
    owner,
    controllerBatch(id, "atlas", "2026-12-13T08:00:04Z"),
  );
  await api(owner, "PUT", controllerPath(id), start); // Start retry never resets Paused.
  assert.equal(
    (await api(coach, "GET", `/sessions/${id}`)).session.recording_state,
    "paused",
  );
  const received = (await db.doc(`sessions/${id}`).get()).get(
    "last_received_at",
  );
  await api(
    owner,
    "PUT",
    controllerPath(id, "/state"),
    captureStatus(id, 2, "recording", "2026-12-13T08:00:08Z"),
  );
  await api(owner, "PUT", controllerPath(id, "/state"), pause); // Older retry cannot regress Resume.
  assert.equal(
    (await api(coach, "GET", `/sessions/${id}`)).session.recording_state,
    "recording",
  );
  assert.ok(
    (await db.doc(`sessions/${id}`).get())
      .get("last_received_at")
      .isEqual(received),
  );
  await api(outsider, "GET", `/sessions/${id}`, undefined, 404);
  await api(null, "PUT", controllerPath(id, "/state"), pause, 401);
  await api(coach, "PUT", controllerPath(id, "/state"), pause, 403);
  const other = await account();
  await api(other, "PUT", controllerPath(id, "/state"), pause, 404);
  const direct = await fetch(
    `http://127.0.0.1:8180/v1/projects/${project}/databases/(default)/documents/sessions/${id}/controller_states/1`,
    { headers: { Authorization: `Bearer ${owner.token}` } },
  );
  assert.equal(direct.status, 403);
});

test("buffered status is monotonic, retry-safe and never reopens an ended session", async () => {
  const owner = await account(),
    { id } = await controllerStart(owner);
  assert.equal(
    (await db.doc(`sessions/${id}`).get()).get("recording_state"),
    "unknown",
  );
  const latest = captureStatus(id, 4, "recording", "2026-12-13T08:00:20Z");
  await api(owner, "PUT", controllerPath(id, "/state"), latest);
  await api(owner, "PUT", controllerPath(id, "/state"), captureStatus(id, 1));
  assert.equal(
    (await db.doc(`sessions/${id}`).get()).get("recording_state"),
    "recording",
  );
  await api(
    owner,
    "PUT",
    controllerPath(id, "/state"),
    captureStatus(id, 5, "paused", "2026-12-13T08:00:10Z"),
    422,
  );
  await api(
    owner,
    "PUT",
    controllerPath(id, "/end"),
    controllerEnd(id, "2026-12-13T08:00:15Z"),
    422,
  );
  await api(owner, "PUT", controllerPath(id, "/end"), controllerEnd(id));
  const ended = (await db.doc(`sessions/${id}`).get()).data();
  await api(
    owner,
    "PUT",
    controllerPath(id, "/state"),
    captureStatus(id, 3, "paused", "2026-12-13T08:00:15Z"),
  );
  await api(owner, "PUT", controllerPath(id, "/state"), latest);
  const after = (await db.doc(`sessions/${id}`).get()).data();
  assert.equal(after.recording_state, "ended");
  assert.ok(
    after.recording_state_uploaded_at.isEqual(
      ended.recording_state_uploaded_at,
    ),
  );
  await api(
    owner,
    "PUT",
    controllerPath(id, "/state"),
    captureStatus(id, 6, "paused", "2026-12-13T08:02:00Z"),
    422,
  );
  await api(
    owner,
    "PUT",
    controllerPath(id, "/state"),
    { ...latest, state_sequence: 0 },
    422,
  );
});
