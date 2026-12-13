import { createHash } from "node:crypto";
import {
  Timestamp,
  Transaction,
  QueryDocumentSnapshot,
} from "firebase-admin/firestore";
import { actor } from "./accounts";
import { db } from "./firebase";
import { Identity, requireCondition } from "./models";
import { readSession } from "./sessions";
import { validate, timestamp } from "./validation";

type Stream = "atlas" | "heart_rate" | "motion";
type Metric = {
  stream: Stream;
  field: string;
  storage_unit: string;
  label: string;
};
export const registry = require("./contracts/metrics.json").metrics as Record<
  string,
  Metric
>;
export const streamPolicy = Object.fromEntries(
  (["atlas", "heart_rate", "motion"] as const).map((stream) => [
    stream,
    {
      fresh_ms: 5000,
      stale_ms: 15000,
      future_tolerance_ms: 5000,
    },
  ]),
);
const streams = ["atlas", "heart_rate", "motion"] as const;
export const samples = (id: string, stream: Stream) =>
  db.collection(`sessions/${id}/${stream}_samples`);
const MAX_SCAN = 20000;

export function metricValue(
  sample: Record<string, unknown> | undefined,
  metric: Metric,
) {
  let value: unknown = sample;
  for (const field of metric.field.split(".")) {
    value =
      value && typeof value === "object"
        ? (value as Record<string, unknown>)[field]
        : null;
  }
  return value === null || value === undefined
    ? { value: null, availability: "missing" }
    : typeof value !== "number" || !Number.isFinite(value)
      ? { value: null, availability: "invalid" }
      : { value, availability: "available" };
}

export function selection(query: Record<string, unknown>): string[] {
  validate("LiveQuery", query);
  const ids = String(query.session_ids).split(",");
  validate("LiveSessionIds", ids);
  return ids;
}

export async function authorizeLive(
  identity: Identity,
  ids: string[],
  tx: Transaction,
) {
  const current = await actor(identity, tx);
  requireCondition(
    current.user.user_type !== "surfer",
    403,
    "COACH_REQUIRED",
    "Live telemetry is for coaches and administrators.",
  );
  const views = [];
  // Authorize the entire set before querying or sending any measurements.
  for (const id of ids) views.push(await readSession(identity, id, tx));
  requireCondition(
    new Set(views.map((view) => view.owner.user_id)).size === ids.length,
    422,
    "DUPLICATE_SURFER",
    "Select one session per surfer.",
  );
  return views;
}

export async function latestInTransaction(
  tx: Transaction,
  id: string,
  now: Timestamp,
  history = false,
) {
  const originals: Partial<Record<Stream, Record<string, unknown>>> = {};
  const status: Record<string, unknown> = {};
  for (const stream of streams) {
    let query = samples(id, stream)
      .orderBy("received_at", "desc")
      .orderBy("sample_id", "desc");
    if (history) query = query.where("received_at", "<=", now);
    const rows = await tx.get(query.limit(1));
    const sample = rows.docs[0]?.data();
    const observed =
      sample?.received_at instanceof Timestamp ? sample.received_at : null;
    const age = observed ? now.toMillis() - observed.toMillis() : null;
    const policy = streamPolicy[stream];
    originals[stream] = sample;
    status[stream] = {
      sample_id: sample?.sample_id ?? null,
      observed_at: observed,
      age_ms: age === null ? null : Math.max(0, age),
      freshness:
        age === null
          ? "never"
          : age < -policy.future_tolerance_ms
            ? "timing_issue"
            : age <= policy.fresh_ms
              ? "fresh"
              : age <= policy.stale_ms
                ? "delayed"
                : "stale",
      ...(stream === "motion"
        ? {
            source_timestamp_ns: sample?.source_timestamp_ns ?? null,
            source_clock: sample?.source_clock ?? null,
          }
        : {}),
    };
  }
  return {
    as_of: now,
    streams: status,
    metrics: Object.fromEntries(
      Object.entries(registry).map(([key, metric]) => {
        const stream = status[metric.stream] as {
          freshness: string;
          observed_at: Timestamp | null;
          sample_id: string | null;
        };
        const reading = metricValue(originals[metric.stream], metric);
        return [
          key,
          {
            ...reading,
            unit: metric.storage_unit,
            observed_at: stream.observed_at,
            sample_id: stream.sample_id,
            ...(stream.freshness === "timing_issue"
              ? { value: null, availability: "timing_issue" }
              : {}),
            ...(history && stream.freshness === "stale"
              ? { value: null, availability: "stale" }
              : {}),
          },
        ];
      }),
    ),
  };
}

export async function snapshot(identity: Identity, ids: string[]) {
  return db.runTransaction(async (tx) => {
    const views = await authorizeLive(identity, ids, tx);
    const now = Timestamp.now();
    const items = [];
    for (const view of views)
      items.push({
        metadata: view,
        latest:
          view.session.ended_at === null
            ? await latestInTransaction(tx, view.session.session_id, now)
            : null,
      });
    return { as_of: now, stream_policy: streamPolicy, items };
  });
}

export async function latest(identity: Identity, id: string) {
  return db.runTransaction(async (tx) => {
    const [view] = await authorizeLive(identity, [id], tx);
    requireCondition(
      view.session.ended_at === null,
      409,
      "SESSION_ENDED",
      "This session ended. Open its history.",
    );
    return {
      ...(await latestInTransaction(tx, id, Timestamp.now())),
      stream_policy: streamPolicy,
    };
  });
}

function range(query: Record<string, unknown>, series: boolean) {
  validate(series ? "SeriesQuery" : "SamplesQuery", query);
  const from = timestamp(String(query.from));
  const to = timestamp(String(query.to));
  requireCondition(
    from.toMillis() <= to.toMillis() &&
      to.toMillis() - from.toMillis() <= 86400000,
    422,
    "INVALID_RANGE",
    "Choose an ordered range of at most 24 hours.",
  );
  return { from, to };
}
function fingerprint(
  id: string,
  stream: Stream,
  from: Timestamp,
  to: Timestamp,
) {
  return createHash("sha256")
    .update(
      JSON.stringify([
        id,
        stream,
        from.seconds,
        from.nanoseconds,
        to.seconds,
        to.nanoseconds,
      ]),
    )
    .digest("hex");
}
function boundary(row: QueryDocumentSnapshot) {
  const time = row.get("received_at") as Timestamp;
  return [time.seconds, time.nanoseconds, row.get("sample_id")];
}

export async function rawSamples(
  identity: Identity,
  id: string,
  query: Record<string, unknown>,
) {
  const { from, to } = range(query, false);
  const stream = query.stream as Stream;
  const limit = query.limit === undefined ? 500 : Number(query.limit);
  requireCondition(
    Number.isInteger(limit) && limit >= 1 && limit <= 2000,
    422,
    "INVALID_PAGE",
    "Choose 1–2000 samples per page.",
  );
  const filter = fingerprint(id, stream, from, to);
  let after: [number, number, string] | undefined;
  if (query.cursor !== undefined) {
    try {
      const decoded = JSON.parse(
        Buffer.from(String(query.cursor), "base64url").toString("utf8"),
      );
      validate("SampleCursor", decoded);
      if (decoded.filter !== filter) throw new Error();
      after = decoded.after;
      new Timestamp(after![0], after![1]);
    } catch {
      requireCondition(
        false,
        422,
        "INVALID_CURSOR",
        "Restart this sample range before continuing.",
      );
    }
  }
  return db.runTransaction(async (tx) => {
    await readSession(identity, id, tx);
    let q = samples(id, stream)
      .where("received_at", ">=", from)
      .where("received_at", "<=", to)
      .orderBy("received_at")
      .orderBy("sample_id")
      .limit(limit + 1);
    if (after) q = q.startAfter(new Timestamp(after[0], after[1]), after[2]);
    const rows = await tx.get(q);
    const selected = rows.docs.slice(0, limit);
    return {
      items: selected.map((row) => row.data()),
      next_cursor:
        rows.size > limit
          ? Buffer.from(
              JSON.stringify({
                filter,
                after: boundary(selected[selected.length - 1]),
              }),
            ).toString("base64url")
          : null,
    };
  });
}

type Point = { at: Timestamp; value: number | null; sample_id: string };
type Bucket = {
  from: Timestamp;
  to: Timestamp;
  first: Point | null;
  last: Point | null;
  min: Point | null;
  max: Point | null;
  has_gap: boolean;
  count: number;
};

export async function series(
  identity: Identity,
  id: string,
  query: Record<string, unknown>,
) {
  const { from, to } = range(query, true);
  const metric = registry[String(query.metric)];
  requireCondition(
    metric,
    422,
    "INVALID_METRIC",
    "Choose a registered metric.",
  );
  const points =
    query.max_points === undefined ? 1200 : Number(query.max_points);
  requireCondition(
    Number.isInteger(points) && points >= 24 && points <= 1200,
    422,
    "INVALID_RESOLUTION",
    "Choose 24–1200 chart points.",
  );
  const buckets = Math.min(
    Math.floor(points / 4),
    Math.max(1, Math.ceil(to.toMillis() - from.toMillis() + 1)),
  );
  const width = Math.max(1, (to.toMillis() - from.toMillis() + 1) / buckets);
  return db.runTransaction(async (tx) => {
    await readSession(identity, id, tx);
    const result: Bucket[] = Array.from({ length: buckets }, (_item, i) => ({
      from: Timestamp.fromMillis(Math.floor(from.toMillis() + i * width)),
      to: Timestamp.fromMillis(
        Math.min(to.toMillis(), Math.floor(from.toMillis() + (i + 1) * width)),
      ),
      first: null,
      last: null,
      min: null,
      max: null,
      has_gap: false,
      count: 0,
    }));
    const q = samples(id, metric.stream)
      .where("received_at", ">=", from)
      .where("received_at", "<=", to)
      .orderBy("received_at")
      .orderBy("sample_id");
    let last: QueryDocumentSnapshot | undefined;
    let scanned = 0;
    let previousTime: number | undefined;
    while (true) {
      const rows = await tx.get(
        last ? q.startAfter(last).limit(1000) : q.limit(1000),
      );
      if (rows.empty) break;
      scanned += rows.size;
      requireCondition(
        scanned <= MAX_SCAN,
        422,
        "RANGE_TOO_DENSE",
        "This chart range is too dense. Choose a shorter window.",
      );
      for (const row of rows.docs) {
        const at = row.get("received_at") as Timestamp;
        const value = metricValue(row.data(), metric).value;
        const point = { at, value, sample_id: row.id };
        const bucket =
          result[
            Math.min(
              buckets - 1,
              Math.floor((at.toMillis() - from.toMillis()) / width),
            )
          ];
        if (!bucket.first) bucket.first = point;
        bucket.last = point;
        bucket.count++;
        if (
          previousTime !== undefined &&
          at.toMillis() - previousTime > streamPolicy[metric.stream].stale_ms
        )
          bucket.has_gap = true;
        previousTime = at.toMillis();
        if (value === null) bucket.has_gap = true;
        else {
          if (!bucket.min || value < bucket.min.value!) bucket.min = point;
          if (!bucket.max || value > bucket.max.value!) bucket.max = point;
        }
      }
      if (rows.size < 1000) break;
      last = rows.docs[rows.size - 1];
    }
    return {
      metric: query.metric,
      unit: metric.storage_unit,
      from,
      to,
      aggregation: "min_max_first_last",
      max_gap_ms: streamPolicy[metric.stream].stale_ms,
      scanned_samples: scanned,
      buckets: result,
    };
  });
}
