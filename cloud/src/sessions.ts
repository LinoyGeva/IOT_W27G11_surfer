import { createHash } from "node:crypto";
import { Timestamp, Transaction } from "firebase-admin/firestore";
import { actor, audit } from "./accounts";
import { db } from "./firebase";
import {
  Actor,
  Group,
  Identity,
  User,
  notFound,
  requireCondition,
} from "./models";
import { cursor, page, validate } from "./validation";

type Filters = {
  mode: "live" | "history";
  scope: "authorized" | "own" | "shared";
  group_id?: string;
  surfer_id?: string;
  from?: string;
  to?: string;
  recent?: "true";
};
type Context = { current: Actor; groups: Map<string, Group> };
type Owner = { user: User; groupIds: string[] };
type Session = {
  session_id: string;
  user_id: string;
  started_at: Timestamp;
  ended_at: Timestamp | null;
  last_received_at: Timestamp | null;
  display_name: string | null;
  sharing_revision: number;
  time_quality?: string;
  recording_state?: string;
  recording_state_changed_at?: Timestamp | null;
  recording_state_uploaded_at?: Timestamp | null;
};
const RECENT_MS = 5000;

function filters(query: Record<string, unknown>): Filters {
  const { limit: _limit, cursor: _cursor, ...input } = query;
  validate("SessionFilters", input);
  requireCondition(
    !input.from ||
      !input.to ||
      Date.parse(String(input.from)) <= Date.parse(String(input.to)),
    422,
    "INVALID_RANGE",
    "The start date must precede the end date.",
  );
  requireCondition(
    !input.recent || input.mode === "live",
    422,
    "INVALID_FILTER",
    "Recent uploads applies to live sessions only.",
  );
  return {
    mode: (input.mode as Filters["mode"]) ?? "history",
    scope: (input.scope as Filters["scope"]) ?? "authorized",
    ...(input.group_id ? { group_id: String(input.group_id) } : {}),
    ...(input.surfer_id ? { surfer_id: String(input.surfer_id) } : {}),
    ...(input.from ? { from: new Date(String(input.from)).toISOString() } : {}),
    ...(input.to ? { to: new Date(String(input.to)).toISOString() } : {}),
    ...(input.recent ? { recent: "true" as const } : {}),
  };
}

async function context(identity: Identity, tx: Transaction): Promise<Context> {
  const current = await actor(identity, tx);
  if (current.user.user_type === "admin") {
    const rows = await tx.get(db.collection("groups"));
    return {
      current,
      groups: new Map(rows.docs.map((row) => [row.id, row.data() as Group])),
    };
  }
  const rows = await tx.get(
    db
      .collection("relations")
      .where("user_id", "==", current.user.user_id)
      .where("membership_status", "==", "approved")
      .orderBy("group_id"),
  );
  const role = current.user.user_type === "surfer" ? "surfer" : "coach";
  const refs = rows.docs
    .filter((row) => row.get("user_type") === role)
    .map((row) => db.doc(`groups/${row.get("group_id")}`));
  const groups = new Map<string, Group>();
  if (refs.length)
    for (const row of await tx.getAll(...refs)) {
      if (row.exists) groups.set(row.id, row.data() as Group);
    }
  return { current, groups };
}

async function owners(
  ctx: Context,
  tx: Transaction,
  f: Filters,
): Promise<Map<string, Owner>> {
  const self = ctx.current.user;
  if (f.group_id && !ctx.groups.has(f.group_id)) throw notFound();
  if (self.user_type === "surfer") {
    requireCondition(
      f.mode === "history" && f.scope !== "authorized",
      403,
      "HISTORY_REQUIRED",
      "Surfers can browse their own or shared history only.",
    );
    if (f.scope === "own") {
      if (f.surfer_id && f.surfer_id !== self.user_id) throw notFound();
      return new Map([
        [self.user_id, { user: self, groupIds: [...ctx.groups.keys()] }],
      ]);
    }
  } else {
    requireCondition(
      f.scope === "authorized",
      422,
      "INVALID_SCOPE",
      "Use authorized sessions for coach viewing.",
    );
  }
  if (self.user_type === "admin") {
    const profiles = f.surfer_id
      ? [await tx.get(db.doc(`users/${f.surfer_id}`))]
      : (
          await tx.get(
            db.collection("users").where("user_type", "==", "surfer"),
          )
        ).docs;
    const memberships = await tx.get(
      db.collection("relations").where("membership_status", "==", "approved"),
    );
    const groupsBySurfer = new Map<string, Set<string>>();
    for (const row of memberships.docs) {
      const groupId = row.get("group_id") as string;
      if (row.get("user_type") !== "surfer" || !ctx.groups.has(groupId))
        continue;
      const owner = row.get("user_id") as string;
      if (!groupsBySurfer.has(owner)) groupsBySurfer.set(owner, new Set());
      groupsBySurfer.get(owner)!.add(groupId);
    }
    const result = new Map<string, Owner>();
    for (const row of profiles) {
      if (!row.exists || row.get("user_type") !== "surfer") continue;
      const groupIds = [...(groupsBySurfer.get(row.id) ?? [])].sort();
      if (!f.group_id || groupIds.includes(f.group_id))
        result.set(row.id, { user: row.data() as User, groupIds });
    }
    if (f.surfer_id && !result.size) throw notFound();
    return result;
  }
  const ids = [...ctx.groups.keys()];
  const membershipGroups = new Map<string, Set<string>>();
  // Firestore disjunctions are bounded; merge memberships before pagination so
  // a surfer/session reached through two groups appears only once.
  for (let start = 0; start < ids.length; start += 30) {
    const rows = await tx.get(
      db
        .collection("relations")
        .where("group_id", "in", ids.slice(start, start + 30))
        .where("membership_status", "==", "approved")
        .orderBy("user_id"),
    );
    for (const row of rows.docs) {
      const id = row.get("user_id") as string;
      if (
        row.get("user_type") !== "surfer" ||
        (f.scope === "shared" && id === self.user_id)
      )
        continue;
      if (!membershipGroups.has(id)) membershipGroups.set(id, new Set());
      membershipGroups.get(id)!.add(row.get("group_id"));
    }
  }
  const eligible = [...membershipGroups].filter(
    ([id, groups]) =>
      (!f.group_id || groups.has(f.group_id)) &&
      (!f.surfer_id || id === f.surfer_id),
  );
  if (f.surfer_id && !eligible.length) throw notFound();
  const result = new Map<string, Owner>();
  if (eligible.length) {
    const profiles = await tx.getAll(
      ...eligible.map(([id]) => db.doc(`users/${id}`)),
    );
    profiles.forEach((row, i) => {
      if (row.get("user_type") === "surfer")
        result.set(row.id, {
          user: row.data() as User,
          groupIds: [...eligible[i][1]].sort(),
        });
    });
  }
  return result;
}

async function metadata(
  ctx: Context,
  tx: Transaction,
  session: Session,
  owner: Owner,
) {
  let ids = owner.groupIds;
  const self = ctx.current.user;
  const own = self.user_id === session.user_id && self.user_type === "surfer";
  if (self.user_type === "surfer") {
    if (session.ended_at === null) return null;
    if (!own) {
      const grants = ids.length
        ? await tx.getAll(
            ...ids.map((id) =>
              db.doc(`sessions/${session.session_id}/group_access/${id}`),
            ),
          )
        : [];
      ids = ids.filter((_id, i) => grants[i].exists);
      if (!ids.length) return null;
    }
  } else if (self.user_type !== "admin" && !ids.length) return null;
  const received = session.last_received_at?.toMillis();
  const age = received === undefined ? null : Date.now() - received;
  return {
    session: {
      ...session,
      time_quality: session.time_quality ?? "unknown",
      recording_state:
        session.ended_at !== null
          ? "ended"
          : (session.recording_state ?? "unknown"),
      recording_state_changed_at: session.recording_state_changed_at ?? null,
      recording_state_uploaded_at: session.recording_state_uploaded_at ?? null,
    },
    owner: owner.user,
    matching_groups: ids.map((id) => ({
      group_id: id,
      group_name: ctx.groups.get(id)!.group_name,
    })),
    capabilities: {
      can_rename: own,
      can_view_live: self.user_type !== "surfer" && session.ended_at === null,
      can_view_history: session.ended_at !== null,
    },
    upload_health:
      age === null
        ? "never"
        : age < -RECENT_MS
          ? "timing_issue"
          : age <= RECENT_MS
            ? "recent"
            : age <= 15000
              ? "delayed"
              : "stale",
  };
}

/** Read-only directory for admin session navigation; does not grant group management. */
export async function listSessionGroups(
  identity: Identity,
  query: Record<string, unknown>,
) {
  const p = page(query);
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    requireCondition(
      current.user.user_type === "admin",
      403,
      "ADMIN_REQUIRED",
      "The global session directory is for administrators.",
    );
    let selection = db
      .collection("groups")
      .orderBy("group_id")
      .limit(p.limit + 1);
    if (p.after) selection = selection.startAfter(p.after);
    const rows = (await tx.get(selection)).docs;
    const selected = rows.slice(0, p.limit);
    return {
      items: selected.map((row) => row.data() as Group),
      next_cursor:
        rows.length > p.limit ? cursor(selected[selected.length - 1].id) : null,
    };
  });
}

export async function listSurfers(
  identity: Identity,
  query: Record<string, unknown>,
) {
  const f = filters(query);
  const p = page(query);
  return db.runTransaction(async (tx) => {
    const ctx = await context(identity, tx);
    const allowed = await owners(ctx, tx, f);
    const ids = [...allowed.keys()]
      .sort()
      .filter((id) => !p.after || id > p.after);
    const selected = ids.slice(0, p.limit);
    return {
      items: selected.map((id) => ({
        user: allowed.get(id)!.user,
        matching_groups: allowed.get(id)!.groupIds.map((group) => ({
          group_id: group,
          group_name: ctx.groups.get(group)!.group_name,
        })),
      })),
      next_cursor:
        ids.length > p.limit ? cursor(selected[selected.length - 1]) : null,
    };
  });
}

export async function listSessions(
  identity: Identity,
  query: Record<string, unknown>,
) {
  const f = filters(query);
  const { limit } = page({ limit: query.limit });
  return db.runTransaction(async (tx) => {
    const ctx = await context(identity, tx);
    const allowed = await owners(ctx, tx, f);
    const fingerprint = createHash("sha256")
      .update(JSON.stringify([ctx.current.user.user_id, f]))
      .digest("hex");
    let after: [number, number, string] | undefined;
    if (query.cursor !== undefined) {
      try {
        if (typeof query.cursor !== "string" || query.cursor.length > 1024)
          throw new Error();
        const decoded = JSON.parse(
          Buffer.from(query.cursor, "base64url").toString("utf8"),
        );
        if (
          !Array.isArray(decoded.after) ||
          decoded.after.length !== 3 ||
          !Number.isInteger(decoded.after[0]) ||
          !Number.isInteger(decoded.after[1])
        )
          throw new Error();
        new Timestamp(decoded.after[0], decoded.after[1]);
        validate("Uuid", decoded.after[2]);
        if (decoded.filter !== fingerprint) throw new Error();
        after = decoded.after;
      } catch {
        requireCondition(
          false,
          422,
          "INVALID_CURSOR",
          "Reload this session list before continuing.",
        );
      }
    }
    const ids = [...allowed.keys()];
    const candidates: Session[] = [];
    for (let start = 0; start < ids.length; start += 30) {
      let q = db
        .collection("sessions")
        .where("user_id", "in", ids.slice(start, start + 30))
        .orderBy("started_at", "desc")
        .orderBy("session_id", "desc")
        .limit(limit + 1);
      if (f.from)
        q = q.where("started_at", ">=", Timestamp.fromDate(new Date(f.from)));
      if (f.to)
        q = q.where("started_at", "<=", Timestamp.fromDate(new Date(f.to)));
      if (after) q = q.startAfter(new Timestamp(after[0], after[1]), after[2]);
      const rows = await tx.get(q);
      candidates.push(...rows.docs.map((row) => row.data() as Session));
    }
    candidates.sort(
      (a, b) =>
        b.started_at.seconds - a.started_at.seconds ||
        b.started_at.nanoseconds - a.started_at.nanoseconds ||
        (a.session_id < b.session_id
          ? 1
          : a.session_id > b.session_id
            ? -1
            : 0),
    );
    const scanned = candidates.slice(0, limit);
    const items = [];
    for (const session of scanned) {
      if ((session.ended_at === null) !== (f.mode === "live")) continue;
      const view = await metadata(
        ctx,
        tx,
        session,
        allowed.get(session.user_id)!,
      );
      if (
        !view ||
        (f.group_id &&
          !view.matching_groups.some((g) => g.group_id === f.group_id)) ||
        (f.recent && view.upload_health !== "recent")
      )
        continue;
      items.push(view);
    }
    const last = scanned[scanned.length - 1];
    return {
      items,
      // Pages bound work even when lifecycle/sharing filters match sparsely.
      // Clients must follow next_cursor, including on an empty page.
      next_cursor:
        candidates.length > limit
          ? Buffer.from(
              JSON.stringify({
                filter: fingerprint,
                after: [
                  last.started_at.seconds,
                  last.started_at.nanoseconds,
                  last.session_id,
                ],
              }),
            ).toString("base64url")
          : null,
    };
  });
}

export async function readSession(
  identity: Identity,
  id: string,
  tx: Transaction,
) {
  const ctx = await context(identity, tx);
  const session = (await tx.get(db.doc(`sessions/${id}`))).data() as
    Session | undefined;
  if (!session) throw notFound();
  const isSurfer = ctx.current.user.user_type === "surfer";
  if (isSurfer && session.ended_at === null) throw notFound();
  const profile = await tx.get(db.doc(`users/${session.user_id}`));
  if (profile.get("user_type") !== "surfer") throw notFound();
  const memberships = await tx.get(
    db
      .collection("relations")
      .where("user_id", "==", session.user_id)
      .where("membership_status", "==", "approved")
      .orderBy("group_id"),
  );
  const owner: Owner = {
    user: profile.data() as User,
    groupIds: memberships.docs
      .filter(
        (row) =>
          row.get("user_type") === "surfer" &&
          ctx.groups.has(row.get("group_id")),
      )
      .map((row) => row.get("group_id") as string),
  };
  const result = await metadata(ctx, tx, session, owner);
  if (!result) throw notFound();
  return result;
}

export async function getSession(identity: Identity, id: string) {
  return db.runTransaction((tx) => readSession(identity, id, tx));
}

export async function renameSession(
  identity: Identity,
  id: string,
  displayName: string | null,
) {
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    const ref = db.doc(`sessions/${id}`);
    const session = (await tx.get(ref)).data() as Session | undefined;
    if (
      !session ||
      current.user.user_type !== "surfer" ||
      session.user_id !== current.user.user_id
    )
      throw notFound();
    tx.update(ref, { display_name: displayName });
    audit(tx, current.user.user_id, "SESSION_RENAMED", { session_id: id });
    return { ...session, display_name: displayName };
  });
}
