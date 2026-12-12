import { randomUUID } from "node:crypto";
import { Timestamp, Transaction } from "firebase-admin/firestore";
import { actor, audit } from "./accounts";
import { db } from "./firebase";
import { Identity, Role, requireCondition } from "./models";
import { relationRef } from "./groups";
import { defaultLayout, layoutOptions, validateLayout } from "./layouts";

const registry = require("./contracts/metrics.json");
const preferences = require("./contracts/preferences.json");
type Json = Record<string, any>;
const clone = (value: Json) => structuredClone(value);

function timezone(value: unknown): string {
  requireCondition(
    typeof value === "string" && (value === "UTC" || value.includes("/")),
    422,
    "INVALID_TIMEZONE",
    "Choose a full timezone identifier, such as Asia/Jerusalem or UTC.",
  );
  try {
    return new Intl.DateTimeFormat("en", { timeZone: value }).resolvedOptions()
      .timeZone;
  } catch {
    requireCondition(
      false,
      422,
      "INVALID_TIMEZONE",
      "Choose a valid timezone identifier.",
    );
  }
}
function defaults(userId: string, role: Role, zone = "UTC"): Json {
  const data: Json = {
    schema_version: 1,
    default_metrics: [...preferences.default_metrics],
    precision_by_metric: clone(preferences.precision_by_metric),
    recent_window_minutes: preferences.recent_window_minutes,
  };
  if (role === "admin") data.log_display = clone(preferences.log_defaults);
  return {
    user_id: userId,
    theme: "light",
    speed_unit: registry.default_speed_unit,
    timezone: zone,
    data_preferences: data,
    revision: 0,
    updated_at: Timestamp.now(),
  };
}
function options(role: Role) {
  return {
    metrics: registry.metrics,
    speed_units: preferences.speed_units,
    precision: registry.precision,
    recent_windows: preferences.recent_windows,
    contexts: Object.fromEntries(
      Object.entries(preferences.contexts as Json).filter(([, item]) =>
        item.roles.includes(role),
      ),
    ),
    timezones: ["UTC", ...Intl.supportedValuesOf("timeZone")],
    ...(role === "admin"
      ? {
          log_columns: preferences.log_columns,
          log_levels: preferences.log_defaults.level_filters,
        }
      : {}),
  };
}
function validPreferences(data: Json, role: Role): void {
  requireCondition(
    [...data.default_metrics, ...Object.keys(data.precision_by_metric)].every(
      (key) => Object.hasOwn(registry.metrics, key),
    ),
    422,
    "INVALID_METRIC",
    "Select metrics from the available list.",
  );
  if (data.log_display) {
    requireCondition(
      role === "admin",
      403,
      "ADMIN_REQUIRED",
      "Log display settings are available to administrators only.",
    );
    requireCondition(
      [...data.log_display.visible_columns, data.log_display.sort_field].every(
        (key) => Object.hasOwn(preferences.log_columns, key),
      ),
      422,
      "INVALID_LOG_COLUMN",
      "Select supported log columns and sort fields.",
    );
  }
}
async function savedSettings(
  tx: Transaction,
  identity: Identity,
  zone = "UTC",
) {
  const current = await actor(identity, tx);
  const ref = db.doc(`user_settings/${current.user.user_id}`);
  const doc = await tx.get(ref);
  const saved = {
    ...defaults(current.user.user_id, current.user.user_type, zone),
    ...doc.data(),
  };
  if (
    current.user.user_type === "admin" &&
    !saved.data_preferences.log_display
  ) {
    saved.data_preferences = {
      ...saved.data_preferences,
      log_display: clone(preferences.log_defaults),
    };
  }
  return { current, ref, exists: doc.exists, saved };
}
export async function getSettings(
  identity: Identity,
  initialTimezone: unknown = "UTC",
) {
  const zone = timezone(initialTimezone);
  return db.runTransaction(async (tx) => {
    const { current, ref, exists, saved } = await savedSettings(
      tx,
      identity,
      zone,
    );
    if (!exists) tx.create(ref, saved);
    return { settings: saved, options: options(current.user.user_type) };
  });
}
export async function updateSettings(identity: Identity, input: Json) {
  if (input.timezone !== undefined)
    input = { ...input, timezone: timezone(input.timezone) };
  return db.runTransaction(async (tx) => {
    const { current, ref, saved } = await savedSettings(tx, identity);
    requireCondition(
      input.expected_revision === saved.revision,
      409,
      "SETTINGS_CONFLICT",
      "Settings changed elsewhere. Your draft has been preserved.",
    );
    const { expected_revision: _revision, ...fields } = input;
    if (fields.data_preferences)
      validPreferences(fields.data_preferences, current.user.user_type);
    const next = {
      ...saved,
      ...fields,
      revision: saved.revision + 1,
      updated_at: Timestamp.now(),
    };
    tx.set(ref, next);
    return { settings: next, options: options(current.user.user_type) };
  });
}
function requireSurfer(role: Role) {
  requireCondition(
    role === "surfer",
    403,
    "SURFER_REQUIRED",
    "Sharing defaults are available to surfers only.",
  );
}
export async function getSharingDefaults(identity: Identity) {
  return db.runTransaction(async (tx) => {
    const { current, ref, exists, saved } = await savedSettings(tx, identity);
    requireSurfer(current.user.user_type);
    const shares = await tx.get(
      db.collection(`users/${current.user.user_id}/default_share_groups`),
    );
    const memberships = shares.empty
      ? []
      : await tx.getAll(
          ...shares.docs.map((doc) =>
            relationRef(doc.id, current.user.user_id),
          ),
        );
    const ids = shares.docs
      .filter((_, i) => memberships[i].get("membership_status") === "approved")
      .map((doc) => doc.id)
      .sort();
    if (!exists) tx.create(ref, saved);
    return { group_ids: ids, settings_revision: saved.revision };
  });
}
export async function updateSharingDefaults(
  identity: Identity,
  input: { group_ids: string[]; expected_settings_revision: number },
) {
  return db.runTransaction(async (tx) => {
    const { current, ref, saved } = await savedSettings(tx, identity);
    requireSurfer(current.user.user_type);
    requireCondition(
      input.expected_settings_revision === saved.revision,
      409,
      "SETTINGS_CONFLICT",
      "Settings changed elsewhere. Review the latest saved version.",
    );
    const collection = db.collection(
      `users/${current.user.user_id}/default_share_groups`,
    );
    const existing = await tx.get(collection);
    const memberships = input.group_ids.length
      ? await tx.getAll(
          ...input.group_ids.map((id) => relationRef(id, current.user.user_id)),
        )
      : [];
    requireCondition(
      memberships.every(
        (member) => member.get("membership_status") === "approved",
      ),
      422,
      "GROUP_NOT_APPROVED",
      "Only your currently approved groups can be selected.",
    );
    existing.docs.forEach((doc) => {
      if (!input.group_ids.includes(doc.id)) tx.delete(doc.ref);
    });
    input.group_ids.forEach((id) =>
      tx.set(collection.doc(id), { group_id: id }),
    );
    tx.set(ref, {
      ...saved,
      revision: saved.revision + 1,
      updated_at: Timestamp.now(),
    });
    audit(tx, current.user.user_id, "SHARING_DEFAULTS_CHANGED", {
      group_ids: input.group_ids,
    });
    return {
      group_ids: [...input.group_ids].sort(),
      settings_revision: saved.revision + 1,
    };
  });
}
function requireContext(context: string, role: Role) {
  requireCondition(
    Object.hasOwn(preferences.contexts, context) &&
      preferences.contexts[context].roles.includes(role),
    403,
    "LAYOUT_FORBIDDEN",
    "This layout context is not available for your role.",
  );
}
export async function listLayouts(identity: Identity) {
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    const contexts = Object.keys(options(current.user.user_type).contexts);
    const docs = await tx.getAll(
      ...contexts.map((context) =>
        db.doc(`users/${current.user.user_id}/layouts/${context}`),
      ),
    );
    return {
      items: docs.map((doc, i) => ({
        context: contexts[i],
        label: preferences.contexts[contexts[i]].label,
        revision: doc.get("revision") ?? 0,
        updated_at: doc.get("updated_at") ?? null,
      })),
    };
  });
}
export async function getLayout(identity: Identity, context: string) {
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    requireContext(context, current.user.user_type);
    const [doc, config] = await tx.getAll(
      db.doc(`users/${current.user.user_id}/layouts/${context}`),
      db.doc(`user_settings/${current.user.user_id}`),
    );
    const defaults = defaultLayout(
      context,
      config.get("data_preferences") ?? {},
    );
    return {
      ...(doc.exists
        ? doc.data()
        : {
            screen_context: context,
            document: defaults,
            revision: 0,
            updated_at: null,
          }),
      defaults,
      catalog: layoutOptions(context),
    };
  });
}
export async function saveLayout(
  identity: Identity,
  context: string,
  input: Json,
  reset = false,
) {
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    requireContext(context, current.user.user_type);
    const ref = db.doc(`users/${current.user.user_id}/layouts/${context}`);
    const [existing, config] = await tx.getAll(
      ref,
      db.doc(`user_settings/${current.user.user_id}`),
    );
    const document = reset
      ? defaultLayout(context, config.get("data_preferences") ?? {})
      : input.document;
    validateLayout(context, document);
    requireCondition(
      (existing.get("revision") ?? 0) === input.expected_revision,
      409,
      "LAYOUT_CONFLICT",
      "This layout changed elsewhere. Your draft has been preserved.",
    );
    const next = {
      layout_id: existing.get("layout_id") ?? randomUUID(),
      user_id: current.user.user_id,
      screen_context: context,
      document,
      revision: input.expected_revision + 1,
      updated_at: Timestamp.now(),
    };
    tx.set(ref, next);
    audit(tx, current.user.user_id, reset ? "LAYOUT_RESET" : "LAYOUT_SAVED", {
      screen_context: context,
      revision: next.revision,
    });
    return {
      ...next,
      defaults: defaultLayout(context, config.get("data_preferences") ?? {}),
      catalog: layoutOptions(context),
    };
  });
}
export const resetLayout = (
  identity: Identity,
  context: string,
  expected: number,
) => saveLayout(identity, context, { expected_revision: expected }, true);
