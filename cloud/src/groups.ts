import { createHash, randomBytes, randomUUID } from "node:crypto";
import { Timestamp, Transaction, Query } from "firebase-admin/firestore";
import { db } from "./firebase";
import { actor, audit, requireVerified } from "./accounts";
import {
  Actor,
  Group,
  Identity,
  Membership,
  Status,
  notFound,
  requireCondition,
} from "./models";
import { cursor } from "./validation";

export const relationRef = (groupId: string, userId: string) =>
  db.doc(`relations/${groupId}_${userId}`);
const cleanupRef = (groupId: string, userId: string) =>
  db.doc(`membership_cleanup/${groupId}_${userId}`);
const tokenHash = (token: string) =>
  createHash("sha256").update(token).digest("hex");
const approved = (member?: Membership) =>
  member?.membership_status === "approved";

export async function access(
  identity: Identity,
  groupId: string,
  tx: Transaction,
  headOnly = false,
): Promise<{ current: Actor; group: Group; member: Membership }> {
  const current = await actor(identity, tx);
  const [groupDoc, memberDoc] = await tx.getAll(
    db.doc(`groups/${groupId}`),
    relationRef(groupId, current.user.user_id),
  );
  const group = groupDoc.data() as Group | undefined;
  const member = memberDoc.data() as Membership | undefined;
  if (
    !group ||
    !approved(member) ||
    (headOnly && group.head_coach_user_id !== current.user.user_id)
  )
    throw notFound();
  return { current, group, member: member! };
}

export async function createGroup(
  identity: Identity,
  groupName: string,
): Promise<Group> {
  requireVerified(identity);
  const groupId = randomUUID();
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    requireCondition(
      current.user.user_type !== "surfer",
      403,
      "COACH_REQUIRED",
      "Only coaches and administrators can create groups.",
    );
    const group: Group = {
      group_id: groupId,
      group_name: groupName,
      head_coach_user_id: current.user.user_id,
    };
    const time = Timestamp.now();
    const membership: Membership = {
      user_id: current.user.user_id,
      group_id: groupId,
      user_type: "coach",
      membership_status: "approved",
      requested_at: time,
      reviewed_at: time,
      reviewed_by: current.user.user_id,
      revision: 1,
    };
    tx.create(db.doc(`groups/${groupId}`), group);
    tx.create(relationRef(groupId, current.user.user_id), membership);
    audit(tx, current.user.user_id, "GROUP_CREATED", { group_id: groupId });
    return group;
  });
}

export async function listGroups(
  identity: Identity,
  limit: number,
  after?: string,
) {
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    let query = db
      .collection("relations")
      .where("user_id", "==", current.user.user_id)
      .where("membership_status", "in", ["approved", "pending"])
      .orderBy("group_id")
      .limit(limit + 1);
    if (after) query = query.startAfter(after);
    const rows = await tx.get(query);
    const selected = rows.docs.slice(0, limit);
    const groups = selected.length
      ? await tx.getAll(
          ...selected.map((row) => db.doc(`groups/${row.get("group_id")}`)),
        )
      : [];
    return {
      items: selected.map((row, i) => ({
        membership: row.data(),
        group: groups[i].data(),
      })),
      next_cursor:
        rows.size > limit
          ? cursor(selected[selected.length - 1].get("group_id"))
          : null,
    };
  });
}

export async function listMembers(
  identity: Identity,
  groupId: string,
  status: "approved" | "pending",
  limit: number,
  after?: string,
) {
  return db.runTransaction(async (tx) => {
    await access(identity, groupId, tx, status === "pending");
    let query = db
      .collection("relations")
      .where("group_id", "==", groupId)
      .where("membership_status", "==", status)
      .orderBy("user_id")
      .limit(limit + 1);
    if (after) query = query.startAfter(after);
    const rows = await tx.get(query);
    const selected = rows.docs.slice(0, limit);
    const profiles = selected.length
      ? await tx.getAll(
          ...selected.map((row) => db.doc(`users/${row.get("user_id")}`)),
        )
      : [];
    return {
      items: selected.map((row, i) => ({
        ...row.data(),
        display_name: profiles[i].get("display_name"),
      })),
      next_cursor:
        rows.size > limit
          ? cursor(selected[selected.length - 1].get("user_id"))
          : null,
    };
  });
}

export async function invite(identity: Identity, groupId: string) {
  const token = randomBytes(24).toString("base64url");
  const expiresAt = Timestamp.fromMillis(Date.now() + 24 * 60 * 60 * 1000);
  await db.runTransaction(async (tx) => {
    const { current } = await access(identity, groupId, tx, true);
    tx.create(db.doc(`invitations/${tokenHash(token)}`), {
      group_id: groupId,
      created_by: current.user.user_id,
      expires_at: expiresAt,
    });
  });
  return { invitation_token: token, expires_at: expiresAt };
}

async function invitation(
  tx: Transaction,
  token: string,
  groupId?: string,
): Promise<Group> {
  const saved = await tx.get(db.doc(`invitations/${tokenHash(token)}`));
  const data = saved.data();
  if (
    !data ||
    data.expires_at.toMillis() <= Date.now() ||
    (groupId && data.group_id !== groupId)
  )
    throw notFound();
  const group = (await tx.get(db.doc(`groups/${data.group_id}`))).data() as
    Group | undefined;
  // Transferring responsibility also invalidates invitations issued by the previous Head Coach.
  if (!group || group.head_coach_user_id !== data.created_by) throw notFound();
  return group;
}

export async function preview(identity: Identity, token: string) {
  return db.runTransaction(async (tx) => {
    await actor(identity, tx);
    const group = await invitation(tx, token);
    const head = await tx.get(db.doc(`users/${group.head_coach_user_id}`));
    return {
      group_id: group.group_id,
      group_name: group.group_name,
      head_coach_name: head.get("display_name"),
    };
  });
}

export async function join(
  identity: Identity,
  groupId: string,
  token: string,
): Promise<Membership> {
  requireVerified(identity);
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    await invitation(tx, token, groupId);
    const ref = relationRef(groupId, current.user.user_id);
    const saved = (await tx.get(ref)).data() as Membership | undefined;
    if (saved && ["approved", "pending"].includes(saved.membership_status))
      return saved;
    const member: Membership = {
      user_id: current.user.user_id,
      group_id: groupId,
      user_type: current.user.user_type === "surfer" ? "surfer" : "coach",
      membership_status: "pending",
      requested_at: Timestamp.now(),
      reviewed_at: null,
      reviewed_by: null,
      revision: (saved?.revision ?? 0) + 1,
    };
    tx.set(ref, member);
    audit(tx, current.user.user_id, "MEMBERSHIP_REQUESTED", {
      group_id: groupId,
      consent: true,
      access_policy_version: 1,
    });
    return member;
  });
}

function scheduleCleanup(
  tx: Transaction,
  groupId: string,
  userId: string,
): void {
  const id = randomUUID();
  tx.set(cleanupRef(groupId, userId), { job_id: id, status: "pending" });
  tx.create(db.doc(`cleanup_jobs/${id}`), {
    user_id: userId,
    group_id: groupId,
    status: "pending",
    after: null,
  });
}

export async function changeMembership(
  identity: Identity,
  groupId: string,
  userId: string,
  action: "approve" | "reject" | "remove" | "withdraw" | "leave",
  expectedRevision: number,
): Promise<Membership> {
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    const self = ["withdraw", "leave"].includes(action);
    if (self && userId !== current.user.user_id) throw notFound();
    const group = (await tx.get(db.doc(`groups/${groupId}`))).data() as
      Group | undefined;
    const callerMembership = (
      await tx.get(relationRef(groupId, current.user.user_id))
    ).data() as Membership | undefined;
    const ref = relationRef(groupId, userId);
    const member = (await tx.get(ref)).data() as Membership | undefined;
    const cleanup = await tx.get(cleanupRef(groupId, userId));
    if (
      !group ||
      !member ||
      (!self &&
        (!approved(callerMembership) ||
          group.head_coach_user_id !== current.user.user_id))
    )
      throw notFound();
    requireCondition(
      member.revision === expectedRevision,
      409,
      "MEMBERSHIP_CONFLICT",
      "This membership changed. Refresh and review the current state.",
    );
    const from: Status = ["remove", "leave"].includes(action)
      ? "approved"
      : "pending";
    requireCondition(
      member.membership_status === from,
      409,
      "MEMBERSHIP_CONFLICT",
      "This action no longer applies. Refresh the group.",
    );
    requireCondition(
      group.head_coach_user_id !== userId,
      409,
      "TRANSFER_REQUIRED",
      "Transfer Head Coach responsibility before leaving or removing this member.",
    );
    if (action === "approve")
      requireCondition(
        cleanup.get("status") !== "pending",
        409,
        "CLEANUP_PENDING",
        "Previous sharing access is being cleared. Retry shortly.",
      );
    const updated: Membership = {
      ...member,
      membership_status:
        action === "approve"
          ? "approved"
          : action === "reject"
            ? "rejected"
            : "removed",
      reviewed_at: Timestamp.now(),
      reviewed_by: current.user.user_id,
      revision: member.revision + 1,
    };
    tx.set(ref, updated);
    if (from === "approved") scheduleCleanup(tx, groupId, userId);
    audit(tx, current.user.user_id, `MEMBERSHIP_${action.toUpperCase()}`, {
      group_id: groupId,
      target_id: userId,
    });
    return updated;
  });
}

export async function renameGroup(
  identity: Identity,
  groupId: string,
  name: string,
) {
  return db.runTransaction(async (tx) => {
    const { group } = await access(identity, groupId, tx, true);
    tx.update(db.doc(`groups/${groupId}`), { group_name: name });
    return { ...group, group_name: name };
  });
}

export async function transfer(
  identity: Identity,
  groupId: string,
  targetId: string,
) {
  return db.runTransaction(async (tx) => {
    const { current, group } = await access(identity, groupId, tx, true);
    const member = (await tx.get(relationRef(groupId, targetId))).data() as
      Membership | undefined;
    const target = await tx.get(db.doc(`users/${targetId}`));
    requireCondition(
      targetId !== current.user.user_id &&
        approved(member) &&
        member?.user_type === "coach" &&
        ["coach", "admin"].includes(target.get("user_type")),
      422,
      "INVALID_HEAD_COACH",
      "Select another approved coach.",
    );
    tx.update(db.doc(`groups/${groupId}`), { head_coach_user_id: targetId });
    audit(tx, current.user.user_id, "HEAD_COACH_TRANSFERRED", {
      group_id: groupId,
      target_id: targetId,
    });
    return { ...group, head_coach_user_id: targetId };
  });
}

export async function sessionMetadata(identity: Identity, sessionId: string) {
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    const session = (await tx.get(db.doc(`sessions/${sessionId}`))).data();
    if (!session) throw notFound();
    const owner = await tx.get(db.doc(`users/${session.user_id}`));
    if (owner.get("user_type") !== "surfer") throw notFound();
    if (current.user.user_type === "surfer") {
      // Peer sharing and telemetry endpoints are introduced in their own phases.
      if (
        session.user_id !== current.user.user_id ||
        !(session.ended_at instanceof Timestamp)
      )
        throw notFound();
    } else {
      const memberships = (userId: string): Query =>
        db
          .collection("relations")
          .where("user_id", "==", userId)
          .where("membership_status", "==", "approved")
          .orderBy("group_id");
      const [viewer, owner] = await Promise.all([
        tx.get(memberships(current.user.user_id)),
        tx.get(memberships(session.user_id)),
      ]);
      const groups = new Set(
        viewer.docs
          .filter((doc) => doc.get("user_type") === "coach")
          .map((doc) => doc.get("group_id")),
      );
      if (
        !owner.docs.some(
          (doc) =>
            doc.get("user_type") === "surfer" &&
            groups.has(doc.get("group_id")),
        )
      )
        throw notFound();
    }
    return session;
  });
}
