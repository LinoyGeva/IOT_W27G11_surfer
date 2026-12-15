const { test } = require("node:test");
const assert = require("node:assert/strict");
const { controllerUploadsEnabled } = require("../lib/controller");

test("online controller uploads require an explicit match to the runtime project", () => {
  const online = { GCLOUD_PROJECT: "aerovision-iot", AEROVISION_CONTROLLER_PROJECT: "aerovision-iot" };
  assert.equal(controllerUploadsEnabled(online), true);
  for (const change of [
    { AEROVISION_CONTROLLER_PROJECT: undefined },
    { AEROVISION_CONTROLLER_PROJECT: "different-project" },
    { FUNCTIONS_EMULATOR: "true" },
    { FIRESTORE_EMULATOR_HOST: "127.0.0.1:8280" },
    { FIREBASE_AUTH_EMULATOR_HOST: "127.0.0.1:9099" },
    { GCLOUD_PROJECT: "demo-aerovision", AEROVISION_CONTROLLER_PROJECT: "demo-aerovision" },
  ]) assert.equal(controllerUploadsEnabled({ ...online, ...change }), false);
});

test("demo controller uploads keep the full existing emulator gate", () => {
  const local = { GCLOUD_PROJECT: "demo-aerovision", FUNCTIONS_EMULATOR: "true",
    FIRESTORE_EMULATOR_HOST: "127.0.0.1:8280", FIREBASE_AUTH_EMULATOR_HOST: "127.0.0.1:9099" };
  assert.equal(controllerUploadsEnabled(local), true);
  assert.equal(controllerUploadsEnabled({ ...local, GCLOUD_PROJECT: "aerovision-iot" }), false);
  assert.equal(controllerUploadsEnabled({ ...local, FIRESTORE_EMULATOR_HOST: undefined }), false);
});
