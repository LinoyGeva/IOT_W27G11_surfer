import { randomUUID } from "node:crypto";
import { Request, Response } from "express";
import { Transaction } from "firebase-admin/firestore";
import { identify } from "./accounts";
import { db } from "./firebase";
import { Identity } from "./models";
import { authorizeLive, selection } from "./telemetry";
import { authorizeHistory } from "./history";

export async function liveEvents(
  req: Request,
  identity: Identity,
  res: Response,
  history = false,
) {
  const ids = selection(req.query);
  const authorize = async (current: Identity, tx: Transaction) =>
    history
      ? (await authorizeHistory(current, ids, tx)).views
      : authorizeLive(current, ids, tx);
  await db.runTransaction((tx) => authorize(identity, tx));
  res.set({ "Content-Type": "text/event-stream", "X-Accel-Buffering": "no" });
  res.flushHeaders();
  res.write("retry: 2000\n\n");
  let closed = false;
  let pulse: NodeJS.Timeout | undefined;
  const close = () => {
    closed = true;
    clearTimeout(pulse);
    res.end();
  };
  const rotation = setTimeout(close, 45000);
  res.on("close", () => {
    closed = true;
    clearTimeout(pulse);
    clearTimeout(rotation);
  });
  const send = async () => {
    try {
      const current = await identify(req.headers.authorization);
      const views = await db.runTransaction((tx) => authorize(current, tx));
      if (closed) return;
      // Invalidations carry no cached measurements. All sessions are checked
      // before every delivery, even while the browser display is frozen.
      const ended = views
        .filter((view) => view.session.ended_at !== null)
        .map((view) => view.session.session_id);
      const event =
        !history && ended.length ? "session_ended" : "sync_required";
      if (!res.write(`id: ${randomUUID()}\nevent: ${event}\ndata: {}\n\n`))
        return close();
      pulse = setTimeout(() => {
        void send();
      }, 2000);
    } catch {
      if (!closed) {
        res.write("event: access_revoked\ndata: {}\n\n");
        close();
      }
    }
  };
  void send();
}
