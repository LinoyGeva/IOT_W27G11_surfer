import { requireCondition } from "./models";
import { validate } from "./validation";

const catalog = require("./contracts/layouts.json");
const metrics = require("./contracts/metrics.json").metrics;
const preferences = require("./contracts/preferences.json");
type Json = Record<string, any>;
const clone = (value: Json) => structuredClone(value);
const kind = (context: string) =>
  context.startsWith("admin_logs_") ? "logs" : "telemetry";
export function layoutOptions(context: string) {
  return {
    ...catalog,
    templates: undefined,
    types: Object.fromEntries(
      Object.entries(catalog.types as Json).filter(
        ([, type]) => type.kind === kind(context),
      ),
    ),
  };
}
export function defaultLayout(context: string, data: Json = {}): Json {
  const widgets = catalog.templates[kind(context)].map((template: Json) => {
    const type = catalog.types[template.type];
    const settings = { ...clone(type.settings), ...clone(template.settings) };
    if (template.type === "metric_card")
      settings.precision =
        data.precision_by_metric?.[settings.metric] ??
        preferences.precision_by_metric[settings.metric] ??
        1;
    if (template.type === "time_chart")
      settings.window_minutes =
        data.recent_window_minutes ?? preferences.recent_window_minutes;
    if (template.type === "values_table")
      settings.metrics = [
        ...(data.default_metrics ?? preferences.default_metrics),
      ];
    if (template.type === "log_table")
      Object.assign(
        settings,
        clone(data.log_display ?? preferences.log_defaults),
      );
    return { widget_id: template.widget_id, type: template.type, settings };
  });
  const arrangements: Json = {};
  for (const [name, breakpoint] of Object.entries(
    catalog.breakpoints as Json,
  )) {
    let x = 0,
      y = 0,
      rowHeight = 0;
    arrangements[name] = widgets.map((widget: Json) => {
      const type = catalog.types[widget.type];
      const w = Math.min(type.default_w, breakpoint.columns),
        h = type.default_h;
      if (x + w > breakpoint.columns) {
        y += rowHeight;
        x = 0;
        rowHeight = 0;
      }
      const cell = { widget_id: widget.widget_id, x, y, w, h };
      x += w;
      rowHeight = Math.max(rowHeight, h);
      return cell;
    });
  }
  return { schema_version: 1, widgets, arrangements };
}
export function validateLayout(context: string, document: Json) {
  validate("LayoutDocument", document);
  const invalid = (condition: unknown, message: string) =>
    requireCondition(condition, 422, "INVALID_LAYOUT", message);
  invalid(
    Buffer.byteLength(JSON.stringify(document)) <= catalog.max_bytes,
    "This layout exceeds the size limit.",
  );
  const definitions = new Map<string, Json>();
  for (const widget of document.widgets as Json[]) {
    invalid(
      !definitions.has(widget.widget_id),
      "Each widget must have a unique identifier.",
    );
    definitions.set(widget.widget_id, widget);
    const type = catalog.types[widget.type];
    invalid(
      type.kind === kind(context),
      "This widget is not available in this screen.",
    );
    const settings = widget.settings;
    if (settings.metric) {
      invalid(
        Object.hasOwn(metrics, settings.metric),
        "Select a registered metric.",
      );
      invalid(
        settings.unit === null ||
          metrics[settings.metric].display_units.includes(settings.unit),
        "This unit does not match the metric.",
      );
    }
    if (settings.metrics)
      invalid(
        settings.metrics.every((key: string) => Object.hasOwn(metrics, key)),
        "Select registered table metrics.",
      );
    if (settings.visible_columns)
      invalid(
        [...settings.visible_columns, settings.sort_field].every(
          (key: string) => Object.hasOwn(preferences.log_columns, key),
        ),
        "Select supported log columns.",
      );
  }
  for (const [name, cells] of Object.entries(
    document.arrangements as Record<string, Json[]>,
  )) {
    invalid(
      cells.length === definitions.size &&
        new Set(cells.map((cell) => cell.widget_id)).size === definitions.size,
      "An arrangement must place each widget once.",
    );
    const columns = catalog.breakpoints[name].columns;
    for (let i = 0; i < cells.length; i++) {
      const cell = cells[i],
        widget = definitions.get(cell.widget_id);
      invalid(widget, "An arrangement references an unknown widget.");
      const type = catalog.types[widget!.type];
      invalid(
        cell.w >= Math.min(columns, type.min_w) &&
          cell.h >= type.min_h &&
          cell.x + cell.w <= columns &&
          cell.y + cell.h <= catalog.max_rows,
        "Keep widgets within the grid and their minimum sizes.",
      );
      invalid(
        !cells
          .slice(0, i)
          .some(
            (other) =>
              cell.x < other.x + other.w &&
              cell.x + cell.w > other.x &&
              cell.y < other.y + other.h &&
              cell.y + cell.h > other.y,
          ),
        "Widgets must not overlap.",
      );
    }
  }
}
