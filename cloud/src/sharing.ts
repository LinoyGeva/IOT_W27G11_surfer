import { createHash, randomUUID } from "node:crypto";
import { Timestamp, Transaction } from "firebase-admin/firestore";
import { actor, audit } from "./accounts";
import { db } from "./firebase";
import { relationRef } from "./groups";
import { Identity, ApiError, notFound, requireCondition } from "./models";
import { page, cursor, validate, timestamp } from "./validation";

export async function approvedShareGroups(
  tx: Transaction,
  owner: string,
  ids: string[],
) {
  const members = ids.length
    ? await tx.getAll(...ids.map((id) => relationRef(id, owner)))
    : [];
  const locks = ids.length
    ? await tx.getAll(
        ...ids.map((id) => db.doc(`membership_cleanup/${id}_${owner}`)),
      )
    : [];
  return ids.filter(
    (_, i) =>
      members[i].get("membership_status") === "approved" &&
      members[i].get("user_type") === "surfer" &&
      locks[i].get("status") !== "pending",
  );
}
async function requireGroups(tx: Transaction, owner: string, ids: string[]) {
  requireCondition(
    (await approvedShareGroups(tx, owner, ids)).length === ids.length,
    422,
    "GROUP_NOT_APPROVED",
    "Select only your currently approved groups. Refresh the group list.",
  );
}
async function surfer(identity: Identity, tx: Transaction) {
  const current = await actor(identity, tx);
  requireCondition(
    current.user.user_type === "surfer",
    403,
    "SURFER_REQUIRED",
    "Only surfers can manage their own sharing.",
  );
  return current.user.user_id;
}
async function owned(identity: Identity, id: string, tx: Transaction) {
  const owner = await surfer(identity, tx),
    ref = db.doc(`sessions/${id}`),
    doc = await tx.get(ref);
  if (!doc.exists || doc.get("user_id") !== owner) throw notFound();
  return { owner, ref, session: doc.data()! };
}
export async function getSharing(identity: Identity, id: string) {
  return db.runTransaction(async (tx) => {
    const { owner, ref, session } = await owned(identity, id, tx);
    const shares = await tx.get(ref.collection("group_access"));
    return {
      session_id: id,
      ended_at: session.ended_at,
      sharing_revision: session.sharing_revision,
      group_ids: await approvedShareGroups(
        tx,
        owner,
        shares.docs.map((doc) => doc.id).sort(),
      ),
    };
  });
}
function replace(
  tx: Transaction,
  ref: FirebaseFirestore.DocumentReference,
  existing: FirebaseFirestore.QuerySnapshot,
  ids: string[],
  revision: number,
) {
  for (const row of existing.docs)
    if (!ids.includes(row.id)) tx.delete(row.ref);
  for (const id of ids)
    tx.set(ref.collection("group_access").doc(id), { group_id: id });
  tx.update(ref, { sharing_revision: revision + 1 });
}
export async function putSharing(
  identity: Identity,
  id: string,
  input: { group_ids: string[]; expected_revision: number },
) {
  return db.runTransaction(async (tx) => {
    const { owner, ref, session } = await owned(identity, id, tx);
    requireCondition(
      session.sharing_revision === input.expected_revision,
      409,
      "SHARING_CONFLICT",
      "Session sharing changed elsewhere. Your draft has been preserved.",
    );
    const existing = await tx.get(ref.collection("group_access"));
    await requireGroups(tx, owner, input.group_ids);
    replace(tx, ref, existing, input.group_ids, session.sharing_revision);
    audit(tx, owner, "SESSION_SHARING_CHANGED", {
      session_id: id,
      group_ids: input.group_ids,
    });
    return {
      session_id: id,
      ended_at: session.ended_at,
      group_ids: [...input.group_ids].sort(),
      sharing_revision: session.sharing_revision + 1,
    };
  });
}
export async function listOwned(
  identity: Identity,
  query: Record<string, unknown>,
) {
  const p = page(query);
  return db.runTransaction(async (tx) => {
    const owner = await surfer(identity, tx);
    let q = db
      .collection("sessions")
      .where("user_id", "==", owner)
      .orderBy("session_id")
      .limit(p.limit + 1);
    if (p.after) q = q.startAfter(p.after);
    const rows = await tx.get(q),
      selected = rows.docs.slice(0, p.limit);
    return {
      items: selected.map((row) => row.data()),
      next_cursor:
        rows.size > p.limit ? cursor(selected[selected.length - 1].id) : null,
    };
  });
}

// Internal integration only: immutable creation identity, no upload/HTTP entry point.
export async function createSessionWithSharing(input: {
  session_id: string;
  user_id: string;
  started_at: string;
}) {
  validate("SessionCreate", input);
  return db.runTransaction((tx) => createSessionInTransaction(tx, input));
}

// Allows authenticated integration writes and sharing initialization to commit
// together. Callers must finish their reads before this helper queues writes.
export async function createSessionInTransaction(
  tx: Transaction,
  input: { session_id: string; user_id: string; started_at: string },
) {
  validate("SessionCreate", input);
  const original = timestamp(input.started_at);
  // Firestore stores UTC timestamps at microsecond precision. Keep an immutable
  // receipt of the original instant so identical nanosecond retries still match.
  const started = new Timestamp(
    original.seconds,
    Math.floor(original.nanoseconds / 1000) * 1000,
  );
  const fingerprint = createHash("sha256")
    .update(
      JSON.stringify([input.user_id, original.seconds, original.nanoseconds]),
    )
    .digest("hex");
  const ref = db.doc(`sessions/${input.session_id}`),
    existing = await tx.get(ref);
  const receiptRef = db.doc(`session_creations/${input.session_id}`);
  const receipt = await tx.get(receiptRef);
  const owner = await tx.get(db.doc(`users/${input.user_id}`));
  requireCondition(
    owner.get("user_type") === "surfer",
    422,
    "INVALID_OWNER",
    "Sessions must belong to a surfer.",
  );
  if (existing.exists) {
    requireCondition(
      existing.get("user_id") === input.user_id &&
        (receipt.exists
          ? receipt.get("fingerprint") === fingerprint
          : (existing.get("started_at") as Timestamp).isEqual(started)),
      409,
      "SESSION_ID_CONFLICT",
      "This session ID already identifies different creation content.",
    );
    return existing.data()!;
  }
  // Reading the settings revision serializes against default-list changes.
  await tx.get(db.doc(`user_settings/${input.user_id}`));
  const defaults = await tx.get(
    db.collection(`users/${input.user_id}/default_share_groups`),
  );
  const groups = await approvedShareGroups(
    tx,
    input.user_id,
    defaults.docs.map((row) => row.id),
  );
  const session = {
    session_id: input.session_id,
    user_id: input.user_id,
    started_at: started,
    ended_at: null,
    last_received_at: null,
    display_name: null,
    sharing_revision: 0,
  };
  tx.create(ref, session);
  tx.create(receiptRef, { fingerprint });
  for (const id of groups)
    tx.create(ref.collection("group_access").doc(id), { group_id: id });
  return session;
}

type Target = { session_id: string; revision: number };
type Selection = { group_ids: string[] };
async function plan(tx: Transaction, owner: string, input: Selection) {
  const ids = [...input.group_ids].sort();
  await requireGroups(tx, owner, ids);
  const members = ids.length
    ? await tx.getAll(...ids.map((id) => relationRef(id, owner)))
    : [];
  const groups = ids.length
    ? await tx.getAll(...ids.map((id) => db.doc(`groups/${id}`)))
    : [];
  const rows = await tx.get(
    db
      .collection("sessions")
      .where("user_id", "==", owner)
      .orderBy("session_id")
      .limit(5001),
  );
  requireCondition(
    rows.size <= 5000,
    422,
    "BULK_TOO_LARGE",
    "Bulk sharing supports up to 5,000 owned sessions. No sessions were changed.",
  );
  const targets: Target[] = rows.docs
    .filter((row) => row.get("ended_at") !== null)
    .map((row) => ({
      session_id: row.id,
      revision: row.get("sharing_revision"),
    }));
  const memberships = Object.fromEntries(
    ids.map((id, i) => [id, members[i].get("revision")]),
  );
  const fingerprint = createHash("sha256")
    .update(JSON.stringify([owner, ids, memberships, targets]))
    .digest("hex");
  return {
    group_ids: ids,
    groups: groups.map((row, i) => ({
      group_id: ids[i],
      group_name: row.get("group_name"),
    })),
    targets,
    memberships,
    preview_token: fingerprint,
    session_count: targets.length,
  };
}
export async function previewBulk(identity: Identity, input: Selection) {
  return db.runTransaction(async (tx) => {
    const owner = await surfer(identity, tx),
      proposed = await plan(tx, owner, input);
    const { targets: _targets, memberships: _members, ...preview } = proposed;
    return { ...preview, idempotency_key: randomUUID() };
  });
}
function publicJob(job: FirebaseFirestore.DocumentData) {
  const {
    targets: _targets,
    memberships: _members,
    preview_token: _token,
    ...publicFields
  } = job;
  return publicFields;
}
export async function applyBulk(
  identity: Identity,
  input: Selection & { preview_token: string; idempotency_key: string },
) {
  return db.runTransaction(async (tx) => {
    const owner = await surfer(identity, tx);
    const requestRef = db.doc(
        `users/${owner}/sharing_requests/${input.idempotency_key}`,
      ),
      prior = await tx.get(requestRef);
    const fingerprint = JSON.stringify([
      [...input.group_ids].sort(),
      input.preview_token,
    ]);
    if (prior.exists) {
      requireCondition(
        prior.get("fingerprint") === fingerprint,
        409,
        "IDEMPOTENCY_CONFLICT",
        "Use a new request after reviewing a different bulk selection.",
      );
      return publicJob(
        (await tx.get(db.doc(`sharing_jobs/${prior.get("job_id")}`))).data()!,
      );
    }
    const lockRef = db.doc(`sharing_bulk/${owner}`),
      lock = await tx.get(lockRef);
    if (lock.exists) {
      const previous = await tx.get(
        db.doc(`sharing_jobs/${lock.get("job_id")}`),
      );
      requireCondition(
        !["pending", "running"].includes(previous.get("status")),
        409,
        "BULK_IN_PROGRESS",
        "A sharing update is already running. Review its progress first.",
      );
    }
    const proposed = await plan(tx, owner, input);
    requireCondition(
      input.preview_token === proposed.preview_token,
      409,
      "BULK_PREVIEW_CHANGED",
      "Sessions, sharing or memberships changed. Preview and confirm again.",
    );
    const id = randomUUID(),
      now = Timestamp.now();
    const job = {
      job_id: id,
      user_id: owner,
      group_ids: proposed.group_ids,
      groups: proposed.groups,
      targets: proposed.targets,
      memberships: proposed.memberships,
      preview_token: input.preview_token,
      session_count: proposed.targets.length,
      processed: 0,
      updated: 0,
      skipped: 0,
      status: proposed.targets.length ? "pending" : "completed",
      message: null,
      created_at: now,
      updated_at: now,
    };
    tx.create(db.doc(`sharing_jobs/${id}`), job);
    tx.create(requestRef, { job_id: id, fingerprint });
    tx.set(lockRef, { job_id: id });
    audit(tx, owner, "BULK_SHARING_REQUESTED", {
      job_id: id,
      session_count: job.session_count,
      group_ids: job.group_ids,
    });
    return publicJob(job);
  });
}
export async function getJob(identity: Identity, id: string) {
  return db.runTransaction(async (tx) => {
    const owner = await surfer(identity, tx),
      job = await tx.get(db.doc(`sharing_jobs/${id}`));
    if (!job.exists || job.get("user_id") !== owner) throw notFound();
    return publicJob(job.data()!);
  });
}
export async function listJobs(identity: Identity) {
  return db.runTransaction(async (tx) => {
    const owner = await surfer(identity, tx),
      rows = await tx.get(
        db
          .collection("sharing_jobs")
          .where("user_id", "==", owner)
          .orderBy("created_at", "desc")
          .orderBy("job_id", "desc")
          .limit(10),
      );
    return { items: rows.docs.map((row) => publicJob(row.data())) };
  });
}

// The committed progress counter is the retry cursor. A target is updated at most
// once; a newer owner edit is skipped, never overwritten by a delayed worker.
export async function runSharingJob(id: string) {
  let more = true;
  while (more) {
    try {
      more = await db.runTransaction(async (tx) => {
        const ref = db.doc(`sharing_jobs/${id}`),
          job = (await tx.get(ref)).data();
        if (!job || !["pending", "running"].includes(job.status)) return false;
        const owner = await tx.get(db.doc(`users/${job.user_id}`));
        requireCondition(
          owner.get("user_type") === "surfer",
          422,
          "OWNER_CHANGED",
          "Owner authorization changed. Review a new bulk request.",
        );
        await requireGroups(tx, job.user_id, job.group_ids);
        const members = job.group_ids.length
          ? await tx.getAll(
              ...job.group_ids.map((group: string) =>
                relationRef(group, job.user_id),
              ),
            )
          : [];
        requireCondition(
          job.group_ids.every(
            (group: string, i: number) =>
              members[i].get("revision") === job.memberships[group],
          ),
          422,
          "MEMBERSHIP_CHANGED",
          "Group membership changed. Review a new bulk request.",
        );
        const target = job.targets[job.processed] as Target;
        const sessionRef = db.doc(`sessions/${target.session_id}`),
          session = await tx.get(sessionRef);
        const entries = await tx.get(sessionRef.collection("group_access"));
        const eligible =
          session.exists &&
          session.get("user_id") === job.user_id &&
          session.get("ended_at") !== null &&
          session.get("sharing_revision") === target.revision;
        if (eligible)
          replace(tx, sessionRef, entries, job.group_ids, target.revision);
        const processed = job.processed + 1,
          done = processed === job.targets.length;
        tx.update(ref, {
          processed,
          updated: job.updated + (eligible ? 1 : 0),
          skipped: job.skipped + (eligible ? 0 : 1),
          status: done ? "completed" : "running",
          updated_at: Timestamp.now(),
        });
        if (done)
          audit(tx, job.user_id, "BULK_SHARING_COMPLETED", {
            job_id: id,
            updated: job.updated + (eligible ? 1 : 0),
            skipped: job.skipped + (eligible ? 0 : 1),
          });
        return !done;
      });
    } catch (failure) {
      if (!(failure instanceof ApiError)) throw failure; // platform retries transient failures
      await db.runTransaction(async (tx) => {
        const ref = db.doc(`sharing_jobs/${id}`),
          job = await tx.get(ref);
        if (["pending", "running"].includes(job.get("status")))
          tx.update(ref, {
            status: "blocked",
            message: failure.message,
            updated_at: Timestamp.now(),
          });
      });
      return;
    }
  }
}
