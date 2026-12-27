import { Timestamp } from "firebase-admin/firestore";

export type Role = "coach" | "surfer" | "admin";
export type Status = "pending" | "approved" | "rejected" | "removed";
export interface User {
  user_id: string;
  display_name: string;
  user_type: Role;
}
export interface Group {
  group_id: string;
  group_name: string;
  head_coach_user_id: string;
}
export interface Membership {
  user_id: string;
  group_id: string;
  user_type: "coach" | "surfer";
  membership_status: Status;
  requested_at: Timestamp;
  reviewed_at: Timestamp | null;
  reviewed_by: string | null;
  revision: number;
}
export interface Identity {
  uid: string;
  email: string | null;
  email_verified: boolean;
  controllerUpload?: {
    grantId: string;
    deviceId: string;
    sessionId: string;
    sequence: number;
    tokenHash: string;
  };
}
export interface Actor extends Identity {
  user: User;
}

export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
  ) {
    super(message);
  }
}
export function requireCondition(
  condition: unknown,
  status: number,
  code: string,
  message: string,
): asserts condition {
  if (!condition) throw new ApiError(status, code, message);
}
export const notFound = () =>
  new ApiError(404, "NOT_FOUND", "This resource is unavailable.");

export function jsonValue(value: unknown): unknown {
  if (value instanceof Timestamp) {
    const iso = value.toDate().toISOString();
    if (value.nanoseconds % 1000000 === 0) return iso;
    return iso.replace(
      /\.\d{3}Z$/,
      `.${String(value.nanoseconds).padStart(9, "0").replace(/0+$/, "")}Z`,
    );
  }
  if (Array.isArray(value)) return value.map(jsonValue);
  if (value && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value).map(([key, item]) => [key, jsonValue(item)]),
    );
  }
  return value;
}
