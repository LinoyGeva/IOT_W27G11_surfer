import { Timestamp, Transaction } from "firebase-admin/firestore";
import { createHash } from "node:crypto";
import { db } from "./firebase";
import { Identity, requireCondition } from "./models";
import { readSession } from "./sessions";
import {
  latestInTransaction,
  samples,
  streamPolicy,
  registry,
} from "./telemetry";
import { validate, timestamp } from "./validation";

export function historySelection(query: Record<string, unknown>, step = false) {
  validate(step ? "HistoryStepQuery" : "HistoryQuery", query);
  const ids = String(query.session_ids).split(",");
  validate("LiveSessionIds", ids);
  return ids;
}

export async function authorizeHistory(
  identity: Identity,
  ids: string[],
  tx: Transaction,
) {
  const views = [];
  for (const id of ids) views.push(await readSession(identity, id, tx));
  requireCondition(
    views.every((view) => view.session.ended_at !== null),
    409,
    "SESSION_OPEN",
    "History is available after the recording ends.",
  );
  requireCondition(
    new Set(views.map((view) => view.owner.user_id)).size === ids.length,
    422,
    "DUPLICATE_SURFER",
    "Select one session per surfer.",
  );
  const from = Math.max(
    ...views.map((view) => view.session.started_at.toMillis()),
  );
  const to = Math.min(
    ...views.map((view) => view.session.ended_at!.toMillis()),
  );
  requireCondition(
    from < to,
    422,
    "NO_COMMON_RANGE",
    "These sessions have no positive common time range. Change the selection.",
  );
  return { views, from, to };
}

function cursor(query: Record<string, unknown>, from: number, to: number) {
  const at =
    query.at === undefined
      ? Timestamp.fromMillis(from)
      : timestamp(String(query.at));
  requireCondition(
    at.toMillis() >= from && at.toMillis() <= to,
    422,
    "CURSOR_OUT_OF_RANGE",
    "Choose a time within the common session range.",
  );
  return at;
}

export async function historySnapshot(
  identity: Identity,
  query: Record<string, unknown>,
) {
  const ids = historySelection(query);
  return db.runTransaction(async (tx) => {
    const { views, from, to } = await authorizeHistory(identity, ids, tx);
    const at = cursor(query, from, to);
    const items = [];
    for (const metadata of views)
      items.push({
        metadata,
        latest: await latestInTransaction(
          tx,
          metadata.session.session_id,
          at,
          true,
        ),
      });
    return {
      as_of: at,
      common_start: Timestamp.fromMillis(from),
      common_end: Timestamp.fromMillis(to),
      stream_policy: streamPolicy,
      items,
    };
  });
}

// Lightweight permission/version checks let a loaded recording stay local while
// still noticing buffered uploads. Every raw page is independently authorized.
export async function historyManifest(
  identity: Identity,
  query: Record<string, unknown>,
) {
  validate("LiveQuery", query);
  const ids = String(query.session_ids).split(",");
  validate("LiveSessionIds", ids);
  return db.runTransaction(async (tx) => {
    const { views, from, to } = await authorizeHistory(identity, ids, tx);
    return {
      common_start: Timestamp.fromMillis(from),
      common_end: Timestamp.fromMillis(to),
      stream_policy: streamPolicy,
      metrics: registry,
      items: views.map((metadata) => ({
        metadata,
        data_version: createHash("sha256")
          .update(
            JSON.stringify([
              metadata.session.started_at,
              metadata.session.ended_at,
              metadata.session.last_received_at,
            ]),
          )
          .digest("hex"),
      })),
    };
  });
}

export async function historyStep(
  identity: Identity,
  query: Record<string, unknown>,
) {
  const ids = historySelection(query, true);
  requireCondition(
    ids.includes(String(query.focus)),
    422,
    "INVALID_FOCUS",
    "Choose a selected surfer.",
  );
  return db.runTransaction(async (tx) => {
    const { from, to } = await authorizeHistory(identity, ids, tx);
    const at = cursor(query, from, to);
    // Pick a stream for this recording, not a different stream at each gap.
    // Equal-time records form one cursor instant; snapshots resolve ties by ID.
    for (const stream of ["atlas", "heart_rate", "motion"] as const) {
      const base = samples(String(query.focus), stream)
        .where("received_at", ">=", Timestamp.fromMillis(from))
        .where("received_at", "<=", Timestamp.fromMillis(to));
      if ((await tx.get(base.limit(1))).empty) continue;
      const next = query.direction === "next";
      const order = next ? "asc" : "desc";
      const rows = await tx.get(
        base
          .where("received_at", next ? ">" : "<", at)
          .orderBy("received_at", order)
          .orderBy("sample_id", order)
          .limit(1),
      );
      return {
        at: rows.docs[0]?.get("received_at") ?? at,
        stream,
        moved: !rows.empty,
      };
    }
    return { at, stream: null, moved: false };
  });
}
