// Synthetic Kotlin -> Auth/Functions/Firestore integration. Never uses a live project.
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { spawnSync } = require("node:child_process");
const { resolve } = require("node:path");
const { initializeApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
assert.equal(process.env.GCLOUD_PROJECT, "demo-aerovision-test");
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8180");
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, "127.0.0.1:9199");
assert.ok(
  process.env.JAVA_HOME && process.env.ANDROID_HOME,
  "Set JAVA_HOME and ANDROID_HOME using the hub guide.",
);
const root = resolve(__dirname, "../..");
initializeApp({ projectId: "demo-aerovision-test" });
const password = `Synthetic-${randomUUID()}`;
async function main() {
  for (const [host, path] of [
    [
      "127.0.0.1:8180",
      "/emulator/v1/projects/demo-aerovision-test/databases/(default)/documents",
    ],
    ["127.0.0.1:9199", "/emulator/v1/projects/demo-aerovision-test/accounts"],
  ])
    assert.equal(
      (await fetch(`http://${host}${path}`, { method: "DELETE" })).status,
      200,
    );
  const emails = ["controller-one@example.test", "controller-two@example.test"];
  for (const email of emails) {
    await getAuth().createUser({ email, password, emailVerified: true });
    const signIn = await fetch(
      "http://127.0.0.1:9199/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key",
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email, password, returnSecureToken: true }),
      },
    );
    assert.equal(signIn.status, 200);
    const token = (await signIn.json()).idToken;
    const registration = await fetch(
      "http://127.0.0.1:5101/demo-aerovision-test/europe-west1/api/api/v1/registration",
      {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({
          display_name: "Synthetic controller surfer",
          user_type: "surfer",
        }),
      },
    );
    assert.equal(registration.status, 200);
  }
  const result = spawnSync(
    resolve(root, "raspberry_pi_hub/gradlew"),
    [
      "-p",
      resolve(root, "raspberry_pi_hub"),
      "--no-daemon",
      "testDebugUnitTest",
      "--tests",
      "org.aerovision.hub.ControllerEmulatorIntegrationTest",
      "--rerun-tasks",
    ],
    {
      cwd: root,
      stdio: "inherit",
      env: {
        ...process.env,
        AEROVISION_CONTROLLER_E2E: "1",
        AEROVISION_TEST_EMAIL: emails[0],
        AEROVISION_TEST_OTHER_EMAIL: emails[1],
        AEROVISION_TEST_PASSWORD: password,
      },
    },
  );
  process.exitCode = result.status ?? 1;
}
main().catch(() => {
  console.error(
    "Synthetic controller integration setup failed; inspect the local emulator log.",
  );
  process.exitCode = 1;
});
