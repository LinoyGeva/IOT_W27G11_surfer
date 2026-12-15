import { createHash, randomUUID } from "node:crypto";
import { FieldValue, Timestamp, Transaction } from "firebase-admin/firestore";
import { Request, Response } from "express";
import { actor, identify } from "./accounts";
import { db } from "./firebase";
import { Identity, notFound, requireCondition } from "./models";
import { timestamp, validate } from "./validation";

const catalog = require("./contracts/logs.json");
const preferences = require("./contracts/preferences.json");
type Json = Record<string, any>;
type Position = [number, number, string];
const collection = () => db.collection("system_logs");
const position = (
  row: FirebaseFirestore.QueryDocumentSnapshot,
  field: string,
): Position => {
  const at = row.get(field) as Timestamp;
  return [at.seconds, at.nanoseconds, row.id];
};
const instant = (at: Position) => new Timestamp(at[0], at[1]);
const encode = (value: Json) =>
  Buffer.from(JSON.stringify(value)).toString("base64url");

export async function requireAdmin(identity: Identity, tx?: Transaction) {
  const current = await actor(identity, tx);
  requireCondition(
    current.user.user_type === "admin",
    403,
    "ADMIN_REQUIRED",
    "Logs are available to administrators only.",
  );
  return current;
}
export async function logOptions(identity: Identity) {
  await requireAdmin(identity);
  return { ...catalog, columns: preferences.log_columns };
}
const sensitive =
  /token|password|secret|authorization|cookie|credential|api.?key|private.?key/i;
function clean(value: any, depth = 0): any {
  if (depth > 6) return "[depth limited]";
  if (typeof value === "string")
    return value.replace(/Bearer\s+\S+/gi, "Bearer [REDACTED]").slice(0, 16000);
  if (Array.isArray(value))
    return value.slice(0, 100).map((item) => clean(item, depth + 1));
  if (value && typeof value === "object")
    return Object.fromEntries(
      Object.entries(value)
        .slice(0, 100)
        .map(([key, item]) => [
          key,
          sensitive.test(key) ? "[REDACTED]" : clean(item, depth + 1),
        ]),
    );
  return value;
}
export function normalizeLog(data: Json): Json {
  const rawLevel = String(data.level ?? "UNKNOWN"),
    rawComponent = String(data.component ?? "OTHER");
  const level = catalog.levels.includes(rawLevel.toUpperCase())
    ? rawLevel.toUpperCase()
    : "UNKNOWN";
  const component = Object.hasOwn(
    catalog.components,
    rawComponent.toUpperCase(),
  )
    ? rawComponent.toUpperCase()
    : "OTHER";
  return {
    log_id: data.log_id,
    session_id: data.session_id ?? null,
    occurred_at: data.occurred_at,
    uploaded_at: data.uploaded_at,
    producer_id: String(data.producer_id ?? "").slice(0, 128),
    level,
    component,
    event_code: String(data.event_code ?? "").slice(0, 128),
    message: clean(String(data.message ?? "")),
    stack_trace:
      data.stack_trace == null ? null : clean(String(data.stack_trace)),
    context: {
      ...clean(
        data.context &&
          typeof data.context === "object" &&
          !Array.isArray(data.context)
          ? data.context
          : {},
      ),
      ...(rawLevel !== level ? { original_level: rawLevel.slice(0, 128) } : {}),
      ...(rawComponent !== component
        ? { original_component: rawComponent.slice(0, 128) }
        : {}),
    },
  };
}
function canonical(value: any): any {
  if (Array.isArray(value)) return value.map(canonical);
  if (value && typeof value === "object")
    return Object.fromEntries(
      Object.keys(value)
        .sort()
        .map((key) => [key, canonical(value[key])]),
    );
  return value;
}
// Trusted integration helper, deliberately not exposed to controllers or clients.
export async function acceptLog(input: Json) {
  validate("LogInput", input);
  requireCondition(
    Buffer.byteLength(JSON.stringify(input)) <= 32768,
    422,
    "LOG_TOO_LARGE",
    "A log must be at most 32 KiB.",
  );
  const occurred = timestamp(input.occurred_at);
  const fingerprint = createHash("sha256")
    .update(
      JSON.stringify(
        canonical({
          ...input,
          occurred_at: [occurred.seconds, occurred.nanoseconds],
        }),
      ),
    )
    .digest("hex");
  const ref = collection().doc(input.log_id);
  await db.runTransaction(async (tx) => {
    const saved = await tx.get(ref);
    if (saved.exists) {
      requireCondition(
        saved.get("_ingest_fingerprint") === fingerprint,
        409,
        "LOG_ID_CONFLICT",
        "This log ID already identifies different content.",
      );
      return;
    }
    tx.create(ref, {
      ...normalizeLog({ ...input, occurred_at: occurred, uploaded_at: null }),
      uploaded_at: FieldValue.serverTimestamp(),
      _ingest_fingerprint: fingerprint,
    });
  });
  return normalizeLog((await ref.get()).data()!);
}
export async function getLog(identity: Identity, id: string) {
  return db.runTransaction(async (tx) => {
    await requireAdmin(identity, tx);
    const row = await tx.get(collection().doc(id));
    if (!row.exists) throw notFound();
    return normalizeLog(row.data()!);
  });
}
function filters(query: Json) {
  validate("LogsQuery", query);
  const mode = query.mode ?? "live",
    basis =
      mode === "history" ? (query.time_basis ?? "occurred_at") : "uploaded_at";
  requireCondition(
    mode === "history" || (!query.from && !query.to && !query.time_basis),
    422,
    "INVALID_LOG_FILTER",
    "Time bounds apply to Historical Logs.",
  );
  requireCondition(
    mode !== "history" || (query.from && query.to),
    422,
    "INVALID_LOG_RANGE",
    "Choose a full historical from/to range.",
  );
  const from = query.from ? timestamp(query.from) : null,
    to = query.to ? timestamp(query.to) : null;
  requireCondition(
    !from || !to || from.toMillis() <= to.toMillis(),
    422,
    "INVALID_LOG_RANGE",
    "From must not follow To.",
  );
  const levels =
    query.levels === undefined
      ? [...catalog.levels]
      : query.levels === ""
        ? []
        : query.levels.split(",");
  requireCondition(
    new Set(levels).size === levels.length &&
      levels.every((level: string) => catalog.levels.includes(level)),
    422,
    "INVALID_LOG_LEVEL",
    "Choose supported log levels.",
  );
  requireCondition(
    !query.component || Object.hasOwn(catalog.components, query.component),
    422,
    "INVALID_COMPONENT",
    "Choose a supported component or Other.",
  );
  requireCondition(
    query.session_scope !== "session" || query.session_id,
    422,
    "SESSION_REQUIRED",
    "Enter a session UUID.",
  );
  requireCondition(
    !query.session_id || query.session_scope === "session",
    422,
    "INVALID_LOG_FILTER",
    "Choose the one-session scope to filter a UUID.",
  );
  const limit = query.limit === undefined ? 100 : Number(query.limit);
  requireCondition(
    Number.isInteger(limit) && limit >= 1 && limit <= 100,
    422,
    "INVALID_PAGE",
    "Choose 1–100 matching logs per page.",
  );
  return {
    mode,
    basis,
    from,
    to,
    levels: levels.sort(),
    producer: query.producer_id ?? null,
    component: query.component ?? null,
    event: query.event_code ?? null,
    scope: query.session_scope ?? "all",
    session: query.session_id ?? null,
    message: (query.message ?? "").toLocaleLowerCase(),
    limit,
  };
}
function decode(token: string, fingerprint: string, kind: string) {
  try {
    const data = JSON.parse(Buffer.from(token, "base64url").toString("utf8"));
    validate("LogCursor", data);
    if (data.filter !== fingerprint || data.kind !== kind) throw Error();
    for (const at of [data.at, data.high, data.low]) if (at) instant(at);
    return data;
  } catch {
    requireCondition(
      false,
      422,
      "INVALID_CURSOR",
      "Restart the log query after changing filters or accounts.",
    );
  }
}
export async function queryLogs(identity: Identity, query: Json) {
  const f = filters(query);
  return db.runTransaction(async (tx) => {
    const current = await requireAdmin(identity, tx);
    const hash = createHash("sha256")
      .update(
        JSON.stringify([
          current.user.user_id,
          {
            ...f,
            mode: f.mode === "history" ? "history" : "live",
            limit: undefined,
          },
        ]),
      )
      .digest("hex");
    const prior = query.cursor ? decode(query.cursor, hash, "page") : null;
    const since = query.since ? decode(query.since, hash, "sync") : null;
    requireCondition(
      (f.mode === "catchup") === Boolean(since),
      422,
      "INVALID_SYNC",
      "Catch-up requires the last live upload cursor.",
    );
    if (prior)
      requireCondition(
        JSON.stringify(prior.low) === JSON.stringify(since?.at ?? null),
        422,
        "INVALID_CURSOR",
        "Keep the original catch-up cursor while paging.",
      );
    if (prior)
      requireCondition(
        prior.basis === f.basis &&
          prior.direction === (f.mode === "catchup" ? "asc" : "desc"),
        422,
        "INVALID_CURSOR",
        "Restart the log query.",
      );
    let base: FirebaseFirestore.Query = collection();
    if (f.from) base = base.where(f.basis, ">=", f.from);
    if (f.to) base = base.where(f.basis, "<=", f.to);
    const head = prior?.high ??
      (
        await tx.get(
          base.orderBy(f.basis, "desc").orderBy("log_id", "desc").limit(1),
        )
      ).docs.map((row) => position(row, f.basis))[0] ?? [
        0,
        0,
        "00000000-0000-0000-0000-000000000000",
      ];
    const direction = f.mode === "catchup" ? "asc" : "desc";
    let ordered = base.orderBy(f.basis, direction).orderBy("log_id", direction);
    if (since) ordered = ordered.where("uploaded_at", ">=", instant(since.at)); // Replay the whole boundary timestamp, including lower-ID ties.
    ordered =
      direction === "asc"
        ? ordered.endAt(instant(head), head[2])
        : ordered.startAt(instant(head), head[2]);
    if (prior) ordered = ordered.startAfter(instant(prior.at), prior.at[2]);
    const rows = f.levels.length
      ? await tx.get(ordered.limit(catalog.scan_page + 1))
      : null;
    const items: Json[] = [];
    let scanned = 0;
    let last: Position | null = null;
    for (const row of rows?.docs.slice(0, catalog.scan_page) ?? []) {
      scanned++;
      last = position(row, f.basis);
      const log = normalizeLog(row.data());
      if (
        (f.producer && log.producer_id !== f.producer) ||
        (f.component && log.component !== f.component) ||
        !f.levels.includes(log.level) ||
        (f.event && log.event_code !== f.event) ||
        (f.scope === "none" && log.session_id !== null) ||
        (f.scope === "session" && log.session_id !== f.session) ||
        (f.message && !log.message.toLocaleLowerCase().includes(f.message))
      )
        continue;
      items.push(log);
      if (items.length === f.limit) break;
    }
    const more = last !== null && scanned < (rows?.size ?? 0);
    const token = (kind: string, at: Position) =>
      encode({
        filter: hash,
        kind,
        at,
        high: kind === "page" ? head : null,
        low: since?.at ?? null,
        basis: f.basis,
        direction,
      });
    return {
      items,
      scanned,
      next_cursor: more ? token("page", last!) : null,
      sync_cursor: f.mode === "history" ? null : token("sync", head),
      sync_at: f.mode === "history" ? null : instant(head),
    };
  });
}
export async function logEvents(
  req: Request,
  identity: Identity,
  res: Response,
) {
  validate("Empty", req.query);
  await requireAdmin(identity);
  res.set({ "Content-Type": "text/event-stream", "X-Accel-Buffering": "no" });
  res.flushHeaders();
  res.write("retry: 2000\n\n");
  let closed = false,
    timer: NodeJS.Timeout | undefined;
  const close = () => {
    closed = true;
    clearTimeout(timer);
    res.end();
  };
  const rotation = setTimeout(close, 45000);
  res.on("close", () => {
    closed = true;
    clearTimeout(timer);
    clearTimeout(rotation);
  });
  const send = async () => {
    try {
      await requireAdmin(await identify(req.headers.authorization));
      if (closed) return;
      if (!res.write(`id: ${randomUUID()}\nevent: sync_required\ndata: {}\n\n`))
        return close();
      timer = setTimeout(() => void send(), 2000);
    } catch {
      if (!closed) {
        res.write("event: access_revoked\ndata: {}\n\n");
        close();
      }
    }
  };
  void send();
}
