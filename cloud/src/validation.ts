import Ajv2020 from "ajv/dist/2020";
import addFormats from "ajv-formats";
import { ApiError } from "./models";
import { Timestamp } from "firebase-admin/firestore";

const ajv = new Ajv2020({ allErrors: false });
addFormats(ajv);
// Build copies the canonical contract into the deployable Functions bundle.
const dashboard = require("./contracts/dashboard.schema.json");
ajv.addSchema(dashboard, "dashboard");
ajv.addSchema(
  dashboard,
  "https://aerovision.local/contracts/dashboard.schema.json",
);
ajv.addSchema(require("./contracts/controller.schema.json"), "controller");

export function validate(name: string, value: unknown): void {
  const [schema, definition] = name.startsWith("controller/")
    ? ["controller", name.slice("controller/".length)]
    : ["dashboard", name];
  const check = ajv.getSchema(`${schema}#/$defs/${definition}`);
  if (!check) throw new Error(`Missing contract: ${name}`);
  if (!check(value))
    throw new ApiError(
      422,
      "INVALID_INPUT",
      "Check the submitted fields and try again.",
    );
}

export function uuid(value: string): string {
  validate("Uuid", value);
  return value;
}

export function timestamp(value: string): Timestamp {
  validate("Timestamp", value);
  try {
    const fraction = value.match(/\.(\d+)/)?.[1] ?? "";
    if (fraction.length > 9) throw new Error();
    return new Timestamp(
      Math.floor(Date.parse(value) / 1000),
      Number(fraction.padEnd(9, "0")),
    );
  } catch {
    throw new ApiError(
      422,
      "INVALID_TIME",
      "Choose a supported UTC instant with at most nine fractional digits.",
    );
  }
}

export function page(query: Record<string, unknown>): {
  limit: number;
  after?: string;
} {
  const limit = query.limit === undefined ? 50 : Number(query.limit);
  if (!Number.isInteger(limit) || limit < 1 || limit > 100)
    throw new ApiError(
      422,
      "INVALID_PAGE",
      "Page size must be between 1 and 100.",
    );
  if (query.cursor === undefined) return { limit };
  try {
    if (typeof query.cursor !== "string" || query.cursor.length > 200)
      throw new Error();
    const decoded = JSON.parse(
      Buffer.from(query.cursor, "base64url").toString("utf8"),
    );
    return { limit, after: uuid(decoded.after) };
  } catch {
    throw new ApiError(422, "INVALID_CURSOR", "This page cursor is invalid.");
  }
}
export const cursor = (after: string) =>
  Buffer.from(JSON.stringify({ after })).toString("base64url");
