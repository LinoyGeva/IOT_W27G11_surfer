import {
  createHash,
  createHmac,
  createPrivateKey,
  createPublicKey,
  hkdfSync,
  randomUUID,
  sign,
  timingSafeEqual,
  verify,
} from "node:crypto";
import { FieldPath, FieldValue, Transaction } from "firebase-admin/firestore";
import { actor, identify } from "./accounts";
import { auth, db } from "./firebase";
import { ApiError, Identity, requireCondition } from "./models";
import { cursor, page, uuid } from "./validation";
import { relationRef } from "./groups";

type Envelope = { payload: string; signature: string };
type Challenge = {
  version: 1;
  project_id: string;
  device_id: string;
  nonce: string;
  target_user_id: string;
  current_user_id: string | null;
  active_grant_id: string | null;
  last_sequence: number;
  setup_sequence: number;
  session_state: "IDLE" | "RECORDING" | "PAUSED";
};
type Claims = {
  version: 1;
  project_id: string;
  device_id: string;
  nonce: string;
  grant_id: string;
  user_id: string;
  uid: string;
  email: string;
  issued_at: string;
  reuse: boolean;
  previous_grant_id: string | null;
  previous_sequence: number;
};
const denied = () =>
  new ApiError(
    403,
    "DEVICE_AUTHORIZATION_REQUIRED",
    "Reconnect the Pi from your verified surfer account.",
  );
const hash = (value: string) =>
  createHash("sha256").update(value).digest("hex");
async function authorizedTarget(
  identity: Identity,
  userId: string,
  tx: Transaction,
) {
  const caller = await actor(identity, tx);
  requireCondition(
    caller.email_verified,
    403,
    "EMAIL_UNVERIFIED",
    "Verify your email before connecting a device.",
  );
  const target = await tx.get(db.doc(`users/${userId}`));
  requireCondition(
    target.exists && target.get("user_type") === "surfer",
    403,
    "SURFER_REQUIRED",
    "Choose an authorized surfer.",
  );
  if (caller.user.user_type === "surfer") {
    requireCondition(
      caller.user.user_id === userId,
      403,
      "SURFER_REQUIRED",
      "Connect using your own surfer account.",
    );
  } else if (caller.user.user_type !== "admin") {
    requireCondition(
      caller.user.user_type === "coach",
      403,
      "COACH_REQUIRED",
      "Device assignment is available to surfers, coaches and admins.",
    );
    const memberships = await tx.get(
      db
        .collection("relations")
        .where("user_id", "==", caller.user.user_id)
        .where("membership_status", "==", "approved")
        .orderBy("group_id"),
    );
    const ids = memberships.docs
      .filter((row) => row.get("user_type") === "coach")
      .map((row) => row.get("group_id") as string);
    const rows = ids.length
      ? await tx.getAll(
          ...ids.map((id) => db.doc(`groups/${id}`)),
          ...ids.map((id) => relationRef(id, userId)),
        )
      : [];
    requireCondition(
      ids.some(
        (_id, i) =>
          rows[i].exists &&
          rows[i + ids.length].get("membership_status") === "approved" &&
          rows[i + ids.length].get("user_type") === "surfer",
      ),
      403,
      "SURFER_NOT_AUTHORIZED",
      "Choose a surfer in one of your approved groups.",
    );
  }
  return caller;
}
// Assignment directory only: this does not expand session/history visibility.
export async function listAssignmentSurfers(
  identity: Identity,
  query: Record<string, unknown>,
) {
  const pagination = page(query);
  return db.runTransaction(async (tx) => {
    const caller = await actor(identity, tx);
    requireCondition(
      caller.user.user_type === "admin",
      403,
      "ADMIN_REQUIRED",
      "Only admins can browse all surfers for device assignment.",
    );
    requireCondition(
      caller.email_verified,
      403,
      "EMAIL_UNVERIFIED",
      "Verify your email before connecting a device.",
    );
    let selection = db
      .collection("users")
      .where("user_type", "==", "surfer")
      .orderBy(FieldPath.documentId())
      .limit(pagination.limit + 1);
    if (pagination.after) selection = selection.startAfter(pagination.after);
    const rows = (await tx.get(selection)).docs;
    const selected = rows.slice(0, pagination.limit);
    return {
      items: selected.map((row) => ({
        user: { user_id: row.id, display_name: row.get("display_name") },
        matching_groups: [],
      })),
      next_cursor:
        rows.length > pagination.limit
          ? cursor(selected[selected.length - 1].id)
          : null,
    };
  });
}
function exact(
  value: unknown,
  fields: string[],
): asserts value is Record<string, any> {
  requireCondition(
    value &&
      typeof value === "object" &&
      !Array.isArray(value) &&
      Object.keys(value).sort().join() === fields.sort().join(),
    422,
    "INVALID_INPUT",
    "Check the device setup fields.",
  );
}
function bytes(value: unknown, max: number): Buffer {
  requireCondition(
    typeof value === "string" &&
      value.length > 0 &&
      value.length <= max &&
      /^[A-Za-z0-9_-]+$/.test(value),
    422,
    "INVALID_INPUT",
    "Invalid device authorization message.",
  );
  const result = Buffer.from(value, "base64url");
  requireCondition(
    result.toString("base64url") === value,
    422,
    "INVALID_INPUT",
    "Invalid device authorization message.",
  );
  return result;
}
function decode<T>(value: unknown): T {
  try {
    return JSON.parse(bytes(value, 4096).toString("utf8")) as T;
  } catch {
    throw new ApiError(
      422,
      "INVALID_INPUT",
      "Invalid device authorization message.",
    );
  }
}
function key(publicKey: string) {
  try {
    const parsed = createPublicKey({
      key: bytes(publicKey, 512),
      format: "der",
      type: "spki",
    });
    requireCondition(
      parsed.asymmetricKeyType === "ec" &&
        parsed.asymmetricKeyDetails?.namedCurve === "prime256v1",
      422,
      "INVALID_INPUT",
      "Unsupported device key.",
    );
    return parsed;
  } catch {
    throw new ApiError(422, "INVALID_INPUT", "Invalid device key.");
  }
}
function signer() {
  const source = process.env.HUB_SIGNING_KEY_B64;
  requireCondition(
    source,
    503,
    "DEVICE_SETUP_UNAVAILABLE",
    "Device account setup is not configured. Retry later.",
  );
  const pem = Buffer.from(source, "base64");
  const privateKey = createPrivateKey(pem);
  const uploadKey = Buffer.from(
    hkdfSync(
      "sha256",
      pem,
      Buffer.from("aerovision-hub-v1"),
      Buffer.from("upload-credentials"),
      32,
    ),
  );
  return {
    token: (id: string) =>
      createHmac("sha256", uploadKey).update(id).digest("base64url"),
    envelope: (claims: Claims): Envelope => {
      const payload = Buffer.from(
        JSON.stringify({
          ...claims,
          upload_token: createHmac("sha256", uploadKey)
            .update(claims.grant_id)
            .digest("base64url"),
        }),
      ).toString("base64url");
      return {
        payload,
        signature: sign(
          "sha256",
          Buffer.from(payload, "base64url"),
          privateKey,
        ).toString("base64url"),
      };
    },
  };
}

/** Phone authenticated by Firebase; signed device challenge binds the response to this Pi/nonce. */
export async function prepareHandoff(identity: Identity, body: unknown) {
  exact(body, ["payload", "signature", "public_key"]);
  const publicKey = body.public_key;
  requireCondition(
    typeof publicKey === "string",
    422,
    "INVALID_INPUT",
    "Invalid device key.",
  );
  requireCondition(
    verify(
      "sha256",
      bytes(body.payload, 4096),
      key(publicKey),
      bytes(body.signature, 256),
    ),
    403,
    "DEVICE_PROOF_REQUIRED",
    "Reconnect the Pi and retry device setup.",
  );
  const challenge = decode<Challenge>(body.payload);
  exact(challenge, [
    "version",
    "project_id",
    "device_id",
    "nonce",
    "target_user_id",
    "current_user_id",
    "active_grant_id",
    "last_sequence",
    "setup_sequence",
    "session_state",
  ]);
  requireCondition(
    challenge.version === 1 &&
      challenge.project_id === process.env.GCLOUD_PROJECT &&
      Number.isSafeInteger(challenge.last_sequence) &&
      Number.isSafeInteger(challenge.setup_sequence) &&
      challenge.setup_sequence > 0 &&
      challenge.setup_sequence <= 1_000_000_000 &&
      challenge.last_sequence >= 0 &&
      challenge.last_sequence <= 1_000_000_000 &&
      ["IDLE", "RECORDING", "PAUSED"].includes(challenge.session_state),
    422,
    "INVALID_INPUT",
    "Invalid device challenge.",
  );
  [challenge.device_id, challenge.nonce, challenge.target_user_id].forEach(
    uuid,
  );
  if (challenge.current_user_id !== null) uuid(challenge.current_user_id);
  if (challenge.active_grant_id !== null) uuid(challenge.active_grant_id);
  const mappings = await db
    .collection("auth_identities")
    .where("user_id", "==", challenge.target_user_id)
    .limit(2)
    .get();
  requireCondition(
    mappings.size === 1,
    403,
    "SURFER_REQUIRED",
    "The surfer account is unavailable.",
  );
  const targetAccount = await auth.getUser(mappings.docs[0].id);
  requireCondition(
    !targetAccount.disabled && targetAccount.emailVerified,
    403,
    "VERIFIED_SURFER_REQUIRED",
    "The selected surfer must have a verified account.",
  );
  const signing = signer(),
    proposed = randomUUID(),
    issuedAt = new Date().toISOString();
  const claims = await db.runTransaction(async (tx) => {
    await authorizedTarget(identity, challenge.target_user_id, tx);
    const mapping = await tx.get(mappings.docs[0].ref);
    requireCondition(
      mapping.get("user_id") === challenge.target_user_id,
      403,
      "SURFER_REQUIRED",
      "The surfer account changed. Retry.",
    );
    const deviceRef = db.doc(`controller_devices/${challenge.device_id}`);
    const handoffRef = db.doc(
      `controller_handoffs/${challenge.device_id}_${challenge.nonce}`,
    );
    const [device, cached] = await tx.getAll(deviceRef, handoffRef);
    const fingerprint = hash(body.payload + "." + publicKey);
    requireCondition(
      !device.exists ||
        (device.get("public_key") === publicKey && !device.get("revoked")),
      403,
      "DEVICE_REVOKED",
      "This Pi is not authorized for device setup.",
    );
    if (cached.exists) {
      requireCondition(
        cached.get("uid") === identity.uid &&
          cached.get("fingerprint") === fingerprint,
        409,
        "HANDOFF_CONFLICT",
        "Reconnect the Pi before trying another account.",
      );
      const grant = await tx.get(
        db.doc(`controller_grants/${cached.get("claims.grant_id")}`),
      );
      requireCondition(
        grant.exists && ["pending", "active"].includes(grant.get("state")),
        409,
        "HANDOFF_CHANGED",
        "Reconnect the Pi and retry.",
      );
      return cached.get("claims") as Claims;
    }
    requireCondition(
      challenge.setup_sequence > (device.get("setup_sequence") ?? 0),
      409,
      "HANDOFF_CHANGED",
      "A newer Pi setup request exists. Reconnect and retry.",
    );
    const currentId = device.exists ? device.get("active_grant_id") : null;
    requireCondition(
      (currentId ?? null) === challenge.active_grant_id,
      409,
      "HANDOFF_CHANGED",
      "Complete the previous Pi connection before switching accounts.",
    );
    const current = currentId
      ? await tx.get(db.doc(`controller_grants/${currentId}`))
      : null;
    if (current)
      requireCondition(
        current.get("user_id") === challenge.current_user_id,
        409,
        "HANDOFF_CHANGED",
        "Reconnect the Pi and retry.",
      );
    const reuse = current?.get("uid") === targetAccount.uid;
    const pendingId = device.exists ? device.get("pending_grant_id") : null;
    const pending = pendingId
      ? await tx.get(db.doc(`controller_grants/${pendingId}`))
      : null;
    const result: Claims = {
      version: 1,
      project_id: challenge.project_id,
      device_id: challenge.device_id,
      nonce: challenge.nonce,
      grant_id: reuse ? currentId : proposed,
      user_id: challenge.target_user_id,
      uid: targetAccount.uid,
      email: targetAccount.email ?? "",
      issued_at: issuedAt,
      reuse,
      previous_grant_id: currentId ?? null,
      previous_sequence: challenge.last_sequence,
    };
    if (!device.exists)
      tx.create(deviceRef, {
        device_id: challenge.device_id,
        public_key: publicKey,
        revoked: false,
        active_grant_id: null,
        pending_grant_id: proposed,
        created_at: FieldValue.serverTimestamp(),
        setup_sequence: challenge.setup_sequence,
      });
    else
      tx.update(deviceRef, {
        ...(reuse ? {} : { pending_grant_id: proposed }),
        setup_sequence: challenge.setup_sequence,
      });
    if (!reuse) {
      if (pending?.exists && pending.get("state") === "pending")
        tx.update(pending.ref, { state: "superseded" });
      tx.create(db.doc(`controller_grants/${proposed}`), {
        ...result,
        issuer_uid: identity.uid,
        state: "pending",
        token_hash: hash(signing.token(proposed)),
        cutoff: null,
        revoked: false,
        created_at: FieldValue.serverTimestamp(),
      });
    }
    tx.create(handoffRef, {
      uid: identity.uid,
      fingerprint,
      claims: result,
      created_at: FieldValue.serverTimestamp(),
    });
    return result;
  });
  return { grant: signing.envelope(claims) };
}

/** A device-signed acceptance can be relayed by any phone; it exposes no account data. */
export async function commitHandoff(body: unknown) {
  exact(body, ["payload", "signature"]);
  const acceptance = decode<{
    version: number;
    project_id: string;
    device_id: string;
    grant_id: string;
    nonce: string;
  }>(body.payload);
  exact(acceptance, [
    "version",
    "project_id",
    "device_id",
    "grant_id",
    "nonce",
  ]);
  requireCondition(
    acceptance.version === 1 &&
      acceptance.project_id === process.env.GCLOUD_PROJECT,
    422,
    "INVALID_INPUT",
    "Invalid device acceptance.",
  );
  [acceptance.device_id, acceptance.grant_id, acceptance.nonce].forEach(uuid);
  const pending = await db
    .doc(`controller_grants/${acceptance.grant_id}`)
    .get();
  if (!pending.exists) throw denied();
  await db.runTransaction(async (tx) => {
    const [device, grant] = await tx.getAll(
      db.doc(`controller_devices/${acceptance.device_id}`),
      db.doc(`controller_grants/${acceptance.grant_id}`),
    );
    requireCondition(
      device.exists &&
        !device.get("revoked") &&
        grant.exists &&
        !grant.get("revoked") &&
        grant.get("device_id") === acceptance.device_id &&
        grant.get("nonce") === acceptance.nonce,
      403,
      "DEVICE_REVOKED",
      "Device authorization is unavailable.",
    );
    requireCondition(
      verify(
        "sha256",
        bytes(body.payload, 4096),
        key(device.get("public_key")),
        bytes(body.signature, 256),
      ),
      403,
      "DEVICE_PROOF_REQUIRED",
      "Invalid device acceptance.",
    );
    if (grant.get("state") === "active" || grant.get("state") === "retired")
      return;
    requireCondition(
      grant.get("state") === "pending" &&
        device.get("pending_grant_id") === acceptance.grant_id &&
        device.get("active_grant_id") === grant.get("previous_grant_id"),
      409,
      "HANDOFF_CHANGED",
      "Device authorization was superseded.",
    );
    const previousId = grant.get("previous_grant_id");
    const previous = previousId
      ? await tx.get(db.doc(`controller_grants/${previousId}`))
      : null;
    if (previous)
      tx.update(previous.ref, {
        state: "retired",
        cutoff: grant.get("previous_sequence"),
      });
    tx.update(grant.ref, {
      state: "active",
      accepted_at: FieldValue.serverTimestamp(),
    });
    tx.update(device.ref, {
      active_grant_id: acceptance.grant_id,
      pending_grant_id: null,
    });
  });
  return { grant_id: acceptance.grant_id, accepted: true };
}

export async function identifyUpload(
  header: string | undefined,
  sessionId: string,
  request: { method: string; path: string; digest: string },
): Promise<Identity> {
  if (!header?.startsWith("Bearer avhub.")) return identify(header);
  const match =
    /^Bearer avhub\.([a-f0-9-]{36})\.([1-9][0-9]{0,9})\.([a-f0-9-]{36})\.([A-Za-z0-9_-]{43})\.([A-Za-z0-9_-]{60,128})$/.exec(
      header,
    );
  if (!match || match[3] !== sessionId) throw denied();
  const grantId = uuid(match[1]),
    sequence = Number(match[2]);
  const grant = await db.doc(`controller_grants/${grantId}`).get();
  const tokenHash = hash(match[4]);
  if (
    !grant.exists ||
    typeof grant.get("token_hash") !== "string" ||
    grant.get("token_hash").length !== tokenHash.length ||
    sequence > 1_000_000_000 ||
    !timingSafeEqual(
      Buffer.from(tokenHash),
      Buffer.from(grant.get("token_hash")),
    )
  )
    throw denied();
  const device = await db
    .doc(`controller_devices/${grant.get("device_id")}`)
    .get();
  const message = [
    "aerovision-upload-v1",
    grantId,
    String(sequence),
    sessionId,
    request.method,
    request.path,
    request.digest,
  ].join("\n");
  if (
    !device.exists ||
    device.get("revoked") ||
    !/^[a-f0-9]{64}$/.test(request.digest) ||
    !verify(
      "sha256",
      Buffer.from(message),
      key(device.get("public_key")),
      bytes(match[5], 256),
    )
  )
    throw denied();
  const account = await auth.getUser(grant.get("uid")).catch(() => {
    throw denied();
  });
  if (account.disabled || !account.emailVerified) throw denied();
  return {
    uid: account.uid,
    email: account.email ?? null,
    email_verified: account.emailVerified,
    controllerUpload: {
      grantId,
      deviceId: grant.get("device_id"),
      sessionId,
      sequence,
      tokenHash,
    },
  };
}

/** Rechecked inside every ingestion transaction, including revocation and retired sequence bounds. */
export async function uploadScope(identity: Identity, tx: Transaction) {
  const proof = identity.controllerUpload;
  if (!proof) return null;
  const grantRef = db.doc(`controller_grants/${proof.grantId}`);
  const slotRef = grantRef
    .collection("session_slots")
    .doc(String(proof.sequence));
  const [grant, device, slot] = await tx.getAll(
    grantRef,
    db.doc(`controller_devices/${proof.deviceId}`),
    slotRef,
  );
  if (
    !grant.exists ||
    !device.exists ||
    grant.get("revoked") ||
    device.get("revoked") ||
    grant.get("uid") !== identity.uid ||
    grant.get("device_id") !== proof.deviceId ||
    grant.get("token_hash") !== proof.tokenHash ||
    !(
      (grant.get("state") === "active" &&
        device.get("active_grant_id") === proof.grantId) ||
      (grant.get("state") === "retired" &&
        proof.sequence <= grant.get("cutoff"))
    )
  )
    throw denied();
  requireCondition(
    !slot.exists || slot.get("session_id") === proof.sessionId,
    409,
    "CONTROLLER_ID_CONFLICT",
    "This recording sequence already identifies another session.",
  );
  return { proof, slot, slotRef, ownerId: grant.get("user_id") as string };
}
