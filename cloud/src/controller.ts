import { createHash } from "node:crypto";
import { FieldValue, Timestamp, Transaction } from "firebase-admin/firestore";
import { actor } from "./accounts";
import { db } from "./firebase";
import { Identity, notFound, requireCondition } from "./models";
import { createSessionInTransaction } from "./sharing";
import { samples } from "./telemetry";
import { timestamp, validate } from "./validation";
import { uploadScope } from "./device-accounts";

type Position = [number, number];
type Stream = "atlas" | "heart_rate" | "motion";
type Sample = {
  sample_id: string;
  session_id: string;
  received_at: string;
} & Record<string, unknown>;
type Start = {
  contract_version: 1;
  session_id: string;
  started_at: string;
  time_quality?: "network_calibrated" | "device_unverified" | "unknown";
  state_tracking?: true;
};
type CaptureState = {
  contract_version: 1;
  session_id: string;
  state_sequence: number;
  state: "recording" | "paused";
  changed_at: string;
};
type End = {
  contract_version: 1;
  session_id: string;
  ended_at: string;
  reason: "user_stop" | "process_interrupted" | "storage_error";
};
type Batch = {
  contract_version: 1;
  batch_id: string;
  session_id: string;
  stream: Stream;
  samples: Sample[];
};

// Demo emulators remain isolated from explicitly configured online uploads.
export function controllerEmulatorEnabled(env = process.env): boolean {
  return (
    env.FUNCTIONS_EMULATOR === "true" &&
    ["demo-aerovision", "demo-aerovision-test"].includes(
      env.GCLOUD_PROJECT ?? "",
    ) &&
    Boolean(env.FIRESTORE_EMULATOR_HOST && env.FIREBASE_AUTH_EMULATOR_HOST)
  );
}
export function controllerUploadsEnabled(env = process.env): boolean {
  if (controllerEmulatorEnabled(env)) return true;
  const project = env.GCLOUD_PROJECT;
  return (
    !env.FUNCTIONS_EMULATOR &&
    !env.FIRESTORE_EMULATOR_HOST &&
    !env.FIREBASE_AUTH_EMULATOR_HOST &&
    typeof project === "string" &&
    /^[a-z][a-z0-9-]{4,28}[a-z0-9]$/.test(project) &&
    !project.startsWith("demo-") &&
    env.AEROVISION_CONTROLLER_PROJECT === project
  );
}
const point = (value: string): Position => {
  const at = timestamp(value);
  return [at.seconds, at.nanoseconds];
};
const compare = (a: Position, b: Position) => a[0] - b[0] || a[1] - b[1];
const stored = (at: Position) =>
  new Timestamp(at[0], Math.floor(at[1] / 1000) * 1000);
const stateRef = (id: string) =>
  db.doc(`sessions/${id}/controller_state/recording`);
function canonical(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(canonical);
  if (value && typeof value === "object")
    return Object.fromEntries(
      Object.entries(value)
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([key, item]) => [key, canonical(item)]),
    );
  return value;
}
const fingerprint = (value: unknown) =>
  createHash("sha256")
    .update(JSON.stringify(canonical(value)))
    .digest("hex");
const same = (condition: unknown) =>
  requireCondition(
    condition,
    409,
    "CONTROLLER_ID_CONFLICT",
    "This ID already identifies different content. Preserve the local data for review.",
  );
function input(
  name: string,
  id: string,
  body: Start | End | Batch | CaptureState,
) {
  validate(`controller/${name}`, body);
  requireCondition(
    body.session_id === id,
    422,
    "SESSION_MISMATCH",
    "The path and payload must identify the same session.",
  );
}
async function surfer(identity: Identity, tx: Transaction) {
  const current = await actor(identity, tx);
  requireCondition(
    current.email_verified && current.user.user_type === "surfer",
    403,
    "VERIFIED_SURFER_REQUIRED",
    "Controller uploads require a verified surfer account.",
  );
  return current.user.user_id;
}
async function owned(identity: Identity, id: string, tx: Transaction) {
  const owner = await surfer(identity, tx);
  const scope = await uploadScope(identity, tx);
  const [session, state] = await tx.getAll(
    db.doc(`sessions/${id}`),
    stateRef(id),
  );
  if (!session.exists || session.get("user_id") !== owner) throw notFound();
  if (
    scope &&
    (scope.ownerId !== owner ||
      !scope.slot.exists ||
      state.get("device_grant_id") !== scope.proof.grantId ||
      state.get("device_session_sequence") !== scope.proof.sequence)
  )
    throw notFound();
  requireCondition(
    state.exists,
    409,
    "CONTROLLER_SESSION_REQUIRED",
    "This session was not created through the controller integration.",
  );
  return { session, state };
}
export async function start(identity: Identity, id: string, body: Start) {
  input("SessionStart", id, body);
  const at = point(body.started_at);
  const hash = fingerprint({ ...body, started_at: at });
  await db.runTransaction(async (tx) => {
    const owner = await surfer(identity, tx);
    const scope = await uploadScope(identity, tx);
    if (scope && scope.ownerId !== owner) throw notFound();
    const [session, state] = await tx.getAll(
      db.doc(`sessions/${id}`),
      stateRef(id),
    );
    if (session.exists) {
      if (session.get("user_id") !== owner) throw notFound();
      same(state.exists && state.get("start_fingerprint") === hash);
      if (scope)
        same(
          scope.slot.exists &&
            state.get("device_grant_id") === scope.proof.grantId &&
            state.get("device_session_sequence") === scope.proof.sequence,
        );
      return;
    }
    same(!state.exists);
    await createSessionInTransaction(tx, {
      session_id: id,
      user_id: owner,
      started_at: body.started_at,
    });
    tx.update(db.doc(`sessions/${id}`), {
      time_quality: body.time_quality ?? "unknown",
      recording_state: body.state_tracking ? "recording" : "unknown",
      recording_state_changed_at: body.state_tracking ? stored(at) : null,
      recording_state_uploaded_at: body.state_tracking
        ? FieldValue.serverTimestamp()
        : null,
    });
    tx.create(stateRef(id), {
      ...(scope
        ? {
            device_grant_id: scope.proof.grantId,
            device_session_sequence: scope.proof.sequence,
          }
        : {}),
      start_position: at,
      start_fingerprint: hash,
      latest_position: null,
      state_sequence: 0,
      state_position: at,
      end_position: null,
      end_fingerprint: null,
      end_reason: null,
      end_ack: null,
      start_ack: {
        contract_version: 1,
        session_id: id,
        operation: "start",
        accepted_at: FieldValue.serverTimestamp(),
      },
    });
    if (scope) tx.create(scope.slotRef, { session_id: id });
  });
  return (await stateRef(id).get()).get("start_ack");
}
export async function end(identity: Identity, id: string, body: End) {
  input("SessionEnd", id, body);
  const at = point(body.ended_at);
  const hash = fingerprint({ ...body, ended_at: at });
  await db.runTransaction(async (tx) => {
    const { session, state } = await owned(identity, id, tx);
    if (state.get("end_fingerprint") !== null) {
      same(state.get("end_fingerprint") === hash);
      return;
    }
    requireCondition(
      compare(at, state.get("start_position")) >= 0 &&
        (!state.get("state_position") ||
          compare(at, state.get("state_position")) >= 0) &&
        (!state.get("latest_position") ||
          compare(at, state.get("latest_position")) >= 0),
      422,
      "INVALID_SESSION_END",
      "The end cannot precede the start or an accepted sample.",
    );
    same(session.get("ended_at") === null);
    tx.update(session.ref, {
      ended_at: stored(at),
      recording_state: "ended",
      recording_state_changed_at: stored(at),
      recording_state_uploaded_at: FieldValue.serverTimestamp(),
    });
    tx.update(state.ref, {
      end_position: at,
      end_fingerprint: hash,
      end_reason: body.reason,
      end_ack: {
        contract_version: 1,
        session_id: id,
        operation: "end",
        accepted_at: FieldValue.serverTimestamp(),
      },
    });
  });
  return (await stateRef(id).get()).get("end_ack");
}
export async function captureState(
  identity: Identity,
  id: string,
  body: CaptureState,
) {
  input("SessionState", id, body);
  const at = point(body.changed_at);
  const hash = fingerprint({ ...body, changed_at: at });
  const receiptRef = db.doc(
    `sessions/${id}/controller_states/${body.state_sequence}`,
  );
  await db.runTransaction(async (tx) => {
    const { session, state } = await owned(identity, id, tx);
    const receipt = await tx.get(receiptRef);
    if (receipt.exists) {
      same(receipt.get("fingerprint") === hash);
      return;
    }
    const previous = state.get("state_sequence") ?? 0;
    const previousAt =
      state.get("state_position") ?? state.get("start_position");
    same(body.state_sequence !== previous);
    requireCondition(
      compare(at, state.get("start_position")) >= 0 &&
        (!state.get("end_position") ||
          compare(at, state.get("end_position")) <= 0) &&
        (body.state_sequence > previous
          ? compare(at, previousAt) >= 0
          : compare(at, previousAt) <= 0),
      422,
      "INVALID_STATE_TIME",
      "Capture status must follow the session's original capture order.",
    );
    if (body.state_sequence > previous) {
      tx.update(state.ref, {
        state_sequence: body.state_sequence,
        state_position: at,
      });
      // Buffered/late pause or resume must never reopen a completed session.
      if (session.get("ended_at") === null)
        tx.update(session.ref, {
          recording_state: body.state,
          recording_state_changed_at: stored(at),
          recording_state_uploaded_at: FieldValue.serverTimestamp(),
        });
    }
    tx.create(receiptRef, {
      fingerprint: hash,
      ack: {
        contract_version: 1,
        session_id: id,
        operation: "state",
        state_sequence: body.state_sequence,
        state: body.state,
        accepted_at: FieldValue.serverTimestamp(),
      },
    });
  });
  return (await receiptRef.get()).get("ack");
}
export async function acceptSamples(
  identity: Identity,
  id: string,
  body: Batch,
) {
  input("SampleBatch", id, body);
  requireCondition(
    Buffer.byteLength(JSON.stringify(body)) <= 131072,
    422,
    "BATCH_TOO_LARGE",
    "A sample batch must be at most 128 KiB.",
  );
  requireCondition(
    new Set(body.samples.map((row) => row.sample_id)).size ===
      body.samples.length && body.samples.every((row) => row.session_id === id),
    422,
    "INVALID_SAMPLE_IDS",
    "Samples must have unique IDs and belong to this session.",
  );
  const rows = body.samples.map((row) => {
    const at = point(row.received_at);
    const normalized = { ...row, received_at: at };
    return { row, at, hash: fingerprint([body.stream, normalized]) };
  });
  const hash = fingerprint({
    ...body,
    samples: rows.map(({ row, at }) => ({ ...row, received_at: at })),
  });
  const receiptRef = db.doc(`controller_batches/${body.batch_id}`);
  await db.runTransaction(async (tx) => {
    const { session, state } = await owned(identity, id, tx);
    const receipt = await tx.get(receiptRef);
    if (receipt.exists) {
      same(receipt.get("fingerprint") === hash);
      return;
    }
    const sampleRefs = rows.map(({ row }) =>
      samples(id, body.stream).doc(row.sample_id),
    );
    const proofRefs = rows.map(({ row }) =>
      db.doc(`controller_samples/${row.sample_id}`),
    );
    const saved = await tx.getAll(...sampleRefs, ...proofRefs);
    const accepted: string[] = [],
      existing: string[] = [];
    let latest: Position | null = state.get("latest_position");
    // Validate every record before queuing any write: no partial acceptance.
    rows.forEach(({ row, at, hash }, i) => {
      requireCondition(
        compare(at, state.get("start_position")) >= 0 &&
          (!state.get("end_position") ||
            compare(at, state.get("end_position")) <= 0),
        422,
        "OUTSIDE_RECORDING",
        "A sample's original reception time must be inside the capture bounds.",
      );
      const proof = saved[i + rows.length];
      if (proof.exists || saved[i].exists) {
        same(
          proof.exists && saved[i].exists && proof.get("fingerprint") === hash,
        );
        existing.push(row.sample_id);
      } else {
        accepted.push(row.sample_id);
        if (latest === null || compare(at, latest) > 0) latest = at;
      }
    });
    rows.forEach(({ row, at, hash }, i) => {
      if (saved[i].exists) return;
      tx.create(sampleRefs[i], { ...row, received_at: stored(at) });
      tx.create(proofRefs[i], {
        session_id: id,
        stream: body.stream,
        fingerprint: hash,
      });
    });
    if (accepted.length) {
      // Reading/writing this common state serializes sample/end races. A retry
      // containing only existing IDs must not advance telemetry freshness.
      tx.update(state.ref, { latest_position: latest });
      tx.update(session.ref, {
        last_received_at: FieldValue.serverTimestamp(),
      });
    }
    tx.create(receiptRef, {
      fingerprint: hash,
      ack: {
        contract_version: 1,
        batch_id: body.batch_id,
        session_id: id,
        stream: body.stream,
        accepted_at: FieldValue.serverTimestamp(),
        accepted_ids: accepted,
        existing_ids: existing,
      },
    });
  });
  return (await receiptRef.get()).get("ack");
}
