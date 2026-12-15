import { parseArgs } from "node:util";
import { randomUUID } from "node:crypto";
import { initializeApp, getApps } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";
import { User, requireCondition } from "./models";
import { validate } from "./validation";

export async function provisionAdmin(
  projectId: string,
  uid: string,
  displayName: string,
): Promise<User> {
  const app =
    getApps().find((item) => item.name === "admin-provisioning") ??
    initializeApp({ projectId }, "admin-provisioning");
  const auth = getAuth(app);
  const db = getFirestore(app);
  const account = await auth.getUser(uid);
  requireCondition(
    account.emailVerified && !account.disabled,
    422,
    "ACCOUNT_NOT_READY",
    "Use an existing, verified, enabled Firebase account.",
  );
  validate("DisplayName", displayName.trim());
  const userId = randomUUID();
  const user = await db.runTransaction(async (tx) => {
    const identityRef = db.doc(`auth_identities/${uid}`);
    const identity = await tx.get(identityRef);
    const profileRef = db.doc(
      `users/${identity.exists ? identity.get("user_id") : userId}`,
    );
    const profile = await tx.get(profileRef);
    requireCondition(
      !profile.exists || profile.get("user_type") !== "surfer",
      409,
      "ROLE_CONFLICT",
      "Use a dedicated admin account or an existing coach account.",
    );
    const result: User = {
      user_id: profileRef.id,
      display_name: displayName.trim(),
      user_type: "admin",
    };
    tx.set(identityRef, { user_id: profileRef.id });
    tx.set(profileRef, result);
    return result;
  });
  await auth.revokeRefreshTokens(uid);
  return user;
}

if (require.main === module) {
  const { values } = parseArgs({
    options: {
      project: { type: "string" },
      uid: { type: "string" },
      name: { type: "string" },
      "confirm-project": { type: "string" },
    },
  });
  const project = values.project;
  if (!project || !values.uid || !values.name)
    throw new Error(
      "Usage: provision-admin --project PROJECT --uid AUTH_UID --name NAME [--confirm-project PROJECT]",
    );
  const authEmulator = Boolean(process.env.FIREBASE_AUTH_EMULATOR_HOST);
  const firestoreEmulator = Boolean(process.env.FIRESTORE_EMULATOR_HOST);
  if (authEmulator !== firestoreEmulator) {
    throw new Error(
      "Configure both emulators, or clear both emulator variables before trusted production administration.",
    );
  }
  const emulator = authEmulator && firestoreEmulator;
  if (
    emulator
      ? !project.startsWith("demo-")
      : project.startsWith("demo-") || values["confirm-project"] !== project
  ) {
    throw new Error(
      "Use demo projects with both emulators, or explicitly confirm the real project with trusted application-default credentials.",
    );
  }
  provisionAdmin(project, values.uid, values.name)
    .then((user) => {
      console.log(`Provisioned admin application UUID: ${user.user_id}`);
    })
    .catch(() => {
      console.error(
        "Admin provisioning failed. Check the project, account verification and trusted credentials.",
      );
      process.exitCode = 1;
    });
}
