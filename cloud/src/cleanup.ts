import { db } from "./firebase";
import { Timestamp } from "firebase-admin/firestore";

// Recoverable, bounded transactions: removing membership revokes reads immediately;
// approval stays blocked until old sharing entries have been cleared.
export async function clearMembershipSharing(jobId: string): Promise<void> {
  let more = true;
  while (more) {
    more = await db.runTransaction(async (tx) => {
      const jobRef = db.doc(`cleanup_jobs/${jobId}`);
      const job = (await tx.get(jobRef)).data();
      if (!job || job.status === "done") return false;
      const lockRef = db.doc(
        `membership_cleanup/${job.group_id}_${job.user_id}`,
      );
      const lock = await tx.get(lockRef);
      if (lock.get("job_id") !== jobId) {
        tx.update(jobRef, { status: "done" });
        return false;
      }
      let query = db
        .collection("sessions")
        .where("user_id", "==", job.user_id)
        .orderBy("session_id")
        .limit(25);
      if (job.after) query = query.startAfter(job.after);
      const sessions = await tx.get(query);
      const accessRefs = sessions.docs.map((session) =>
        session.ref.collection("group_access").doc(job.group_id),
      );
      const access = accessRefs.length ? await tx.getAll(...accessRefs) : [];
      const defaultRef = db.doc(
        `users/${job.user_id}/default_share_groups/${job.group_id}`,
      );
      const settingsRef = db.doc(`user_settings/${job.user_id}`);
      const [defaultShare, settings] = await tx.getAll(defaultRef, settingsRef);
      if (defaultShare.exists) {
        tx.delete(defaultRef);
        if (settings.exists)
          tx.update(settingsRef, {
            revision: settings.get("revision") + 1,
            updated_at: Timestamp.now(),
          });
      }
      access.forEach((entry, i) => {
        if (entry.exists) {
          tx.delete(accessRefs[i]);
          tx.update(sessions.docs[i].ref, {
            sharing_revision:
              (sessions.docs[i].get("sharing_revision") ?? 0) + 1,
          });
        }
      });
      if (sessions.size < 25) {
        tx.update(jobRef, { status: "done" });
        tx.update(lockRef, { status: "done" });
        return false;
      }
      tx.update(jobRef, {
        after: sessions.docs[sessions.size - 1].get("session_id"),
      });
      return true;
    });
  }
}
