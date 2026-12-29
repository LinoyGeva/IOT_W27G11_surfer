const { test } = require("node:test");
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { validate } = require("../lib/validation");

assert.equal(process.env.GCLOUD_PROJECT, "demo-aerovision-test");
const base =
  "http://127.0.0.1:5101/demo-aerovision-test/europe-west1/api/api/v1";

test("clock bootstrap is public, fresh and uncached without exposing app data", async () => {
  for (let i = 0; i < 2; i++) {
    const nonce = randomUUID(),
      before = Date.now();
    const reply = await fetch(`${base}/controller/time?nonce=${nonce}`);
    const after = Date.now(),
      body = await reply.json();
    assert.equal(reply.status, 200);
    assert.equal(reply.headers.get("cache-control"), "no-store");
    validate("controller/ClockReply", body);
    assert.equal(body.nonce, nonce);
    assert.ok(
      Date.parse(body.server_time) >= before &&
        Date.parse(body.server_time) <= after,
    );
    assert.deepEqual(Object.keys(body).sort(), [
      "contract_version",
      "nonce",
      "server_time",
    ]);
  }
  assert.equal((await fetch(`${base}/me`)).status, 401);
});

test("clock bootstrap rejects missing, malformed, duplicate and unrelated query fields", async () => {
  const nonce = randomUUID();
  for (const query of [
    "",
    "?nonce=bad",
    `?nonce=${nonce}&extra=1`,
    `?nonce=${nonce}&nonce=${nonce}`,
  ]) {
    assert.equal((await fetch(`${base}/controller/time${query}`)).status, 422);
  }
});
