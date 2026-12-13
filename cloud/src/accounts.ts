import { randomUUID } from "node:crypto";
import { Transaction, Timestamp, FieldValue } from "firebase-admin/firestore";
import { auth, db } from "./firebase";
import { Actor, ApiError, Identity, User, requireCondition } from "./models";

export async function identify(header: string | undefined): Promise<Identity> {
  const match = header?.match(/^Bearer (\S+)$/);
  if (!match)
    throw new ApiError(401, "UNAUTHENTICATED", "Please sign in again.");
  try {
    const token = await auth.verifyIdToken(match[1], true);
    const account = await auth.getUser(token.uid);
    if (account.disabled) throw new Error();
    return {
      uid: account.uid,
      email: account.email ?? null,
      email_verified: account.emailVerified,
    };
  } catch {
    throw new ApiError(401, "UNAUTHENTICATED", "Please sign in again.");
  }
}

export async function actor(
  identity: Identity,
  tx?: Transaction,
): Promise<Actor> {
  const get = (ref: FirebaseFirestore.DocumentReference) =>
    tx ? tx.get(ref) : ref.get();
  const mapping = await get(db.doc(`auth_identities/${identity.uid}`));
  if (!mapping.exists)
    throw new ApiError(
      404,
      "PROFILE_REQUIRED",
      "Complete your account profile.",
    );
  const profile = await get(db.doc(`users/${mapping.get("user_id")}`));
  requireCondition(
    profile.exists,
    404,
    "PROFILE_REQUIRED",
    "Complete your account profile.",
  );
  return { ...identity, user: profile.data() as User };
}

export async function register(
  identity: Identity,
  input: { display_name: string; user_type: "coach" | "surfer" },
): Promise<User> {
  const userId = randomUUID();
  return db.runTransaction(async (tx) => {
    const mapping = db.doc(`auth_identities/${identity.uid}`);
    const existing = await tx.get(mapping);
    if (existing.exists) {
      const saved = await tx.get(db.doc(`users/${existing.get("user_id")}`));
      requireCondition(
        saved.exists,
        409,
        "PROFILE_CONFLICT",
        "Contact the administrator about this account.",
      );
      return saved.data() as User;
    }
    const user: User = {
      user_id: userId,
      display_name: input.display_name,
      user_type: input.user_type,
    };
    tx.create(mapping, { user_id: userId });
    tx.create(db.doc(`users/${userId}`), user);
    return user;
  });
}

export async function updateProfile(
  identity: Identity,
  displayName: string,
): Promise<User> {
  return db.runTransaction(async (tx) => {
    const current = await actor(identity, tx);
    const user = { ...current.user, display_name: displayName };
    tx.update(db.doc(`users/${user.user_id}`), { display_name: displayName });
    return user;
  });
}

export function requireVerified(identity: Identity): void {
  requireCondition(
    identity.email_verified,
    403,
    "EMAIL_UNVERIFIED",
    "Verify your email address before joining or creating a group.",
  );
}

export function audit(
  tx: Transaction,
  actorId: string,
  eventCode: string,
  context: Record<string, unknown>,
): void {
  const time = Timestamp.now();
  const id = randomUUID();
  tx.create(db.doc(`system_logs/${id}`), {
    log_id: id,
    session_id: null,
    occurred_at: time,
    uploaded_at: FieldValue.serverTimestamp(),
    producer_id: "dashboard-api",
    component: "OTHER",
    level: "INFO",
    event_code: eventCode,
    message: eventCode,
    context: {
      actor_id: actorId,
      original_component: "dashboard-api",
      ...context,
    },
    stack_trace: null,
  });
}
