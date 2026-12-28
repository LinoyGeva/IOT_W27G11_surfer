import express, { Request, Response, NextFunction } from "express";
import { randomUUID, createHash } from "node:crypto";
import { actor, identify, register, updateProfile } from "./accounts";
import { ApiError, Identity, jsonValue } from "./models";
import * as groups from "./groups";
import { validate, uuid, page } from "./validation";
import * as settings from "./settings";
import * as sharing from "./sharing";
import * as logs from "./logs";
import * as controller from "./controller";
import * as sessions from "./sessions";
import * as telemetry from "./telemetry";
import { historyManifest, historySnapshot, historyStep } from "./history";
import { liveEvents } from "./telemetry-events";
import {
  listAssignmentSurfers,
  prepareHandoff,
  commitHandoff,
  identifyUpload,
} from "./device-accounts";

type Handler = (
  req: Request,
  identity: Identity,
  res: Response,
) => Promise<unknown>;

export function createApp() {
  const app = express();
  app.disable("x-powered-by");
  app.use((_req, res, next) => {
    res.locals.requestId = randomUUID();
    res.set({
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
    });
    next();
  });
  if (process.env.FUNCTIONS_EMULATOR === "true") {
    app.use((req, res, next) => {
      if (
        ["http://localhost:5555", "http://127.0.0.1:5555"].includes(
          req.headers.origin ?? "",
        )
      ) {
        res.set({
          "Access-Control-Allow-Origin": req.headers.origin!,
          Vary: "Origin",
          "Access-Control-Allow-Headers":
            "Authorization, Content-Type, Last-Event-ID",
          "Access-Control-Allow-Methods":
            "GET, POST, PUT, PATCH, DELETE, OPTIONS",
        });
      }
      if (req.method === "OPTIONS") {
        res.sendStatus(204);
        return;
      }
      next();
    });
  }
  const controllerUploads = controller.controllerUploadsEnabled();
  if (controllerUploads)
    app.use(
      "/api/v1/controller",
      express.json({
        limit: "128kb",
        verify: (_req, res, buffer) => {
          (res as Response).locals.uploadDigest = createHash("sha256")
            .update(buffer)
            .digest("hex");
        },
      }),
    );
  app.use(express.json({ limit: "16kb" }));
  const router = express.Router();
  const route = (
    method: "get" | "post" | "put" | "patch" | "delete",
    path: string,
    handler: Handler,
    input?: string,
  ) => {
    router[method](path, (req, res, next) => {
      Promise.resolve()
        .then(async () => {
          const identity = path.startsWith("/controller/sessions/")
            ? await identifyUpload(
                req.headers.authorization,
                uuid(req.params.id),
                {
                  method: req.method,
                  path: req.path,
                  digest:
                    res.locals.uploadDigest ??
                    (Buffer.isBuffer(
                      (req as Request & { rawBody?: Buffer }).rawBody,
                    )
                      ? createHash("sha256")
                          .update(
                            (req as Request & { rawBody: Buffer }).rawBody,
                          )
                          .digest("hex")
                      : ""),
                },
              )
            : await identify(req.headers.authorization);
          if (input) validate(input, req.body);
          const result = await handler(req, identity, res);
          if (!res.headersSent) res.json(jsonValue(result));
        })
        .catch(next);
    });
  };
  // Public infrastructure metadata only. No account, app data or Firestore access.
  router.get("/controller/time", (req, res, next) => {
    try {
      validate("controller/ClockQuery", req.query);
      res.json({
        contract_version: 1,
        nonce: req.query.nonce,
        server_time: new Date().toISOString(),
      });
    } catch (error) {
      next(error);
    }
  });
  route(
    "post",
    "/registration",
    async (req, identity) => register(identity, req.body),
    "RegistrationProfile",
  );
  route("get", "/logs/options", async (_req, identity) =>
    logs.logOptions(identity),
  );
  if (controllerUploads) {
    route("get", "/controller/surfers", async (req, identity) =>
      listAssignmentSurfers(identity, req.query),
    );
    route("post", "/controller/handoffs", async (req, identity) =>
      prepareHandoff(identity, req.body),
    );
    router.post("/controller/handoffs/commit", (req, res, next) => {
      Promise.resolve()
        .then(() => commitHandoff(req.body))
        .then((result) => res.json(result))
        .catch(next);
    });
    route("put", "/controller/sessions/:id", async (req, identity) => {
      validate("Empty", req.query);
      return controller.start(identity, uuid(req.params.id), req.body);
    });
    route("put", "/controller/sessions/:id/end", async (req, identity) => {
      validate("Empty", req.query);
      return controller.end(identity, uuid(req.params.id), req.body);
    });
    route("put", "/controller/sessions/:id/state", async (req, identity) => {
      validate("Empty", req.query);
      return controller.captureState(identity, uuid(req.params.id), req.body);
    });
    route("post", "/controller/sessions/:id/samples", async (req, identity) => {
      validate("Empty", req.query);
      return controller.acceptSamples(identity, uuid(req.params.id), req.body);
    });
  }
  route("get", "/logs/events", logs.logEvents);
  route("get", "/logs", async (req, identity) =>
    logs.queryLogs(identity, req.query),
  );
  route("get", "/logs/:id", async (req, identity) =>
    logs.getLog(identity, uuid(req.params.id)),
  );
  route("get", "/me", async (_req, identity) => ({
    user: (await actor(identity)).user,
    email: identity.email,
    email_verified: identity.email_verified,
  }));
  route(
    "patch",
    "/me",
    async (req, identity) => updateProfile(identity, req.body.display_name),
    "ProfileUpdate",
  );
  route("get", "/settings", async (req, identity) =>
    settings.getSettings(identity, req.query.timezone ?? "UTC"),
  );
  route(
    "patch",
    "/settings",
    async (req, identity) => settings.updateSettings(identity, req.body),
    "SettingsPatch",
  );
  route("get", "/sharing-defaults", async (_req, identity) =>
    settings.getSharingDefaults(identity),
  );
  route(
    "put",
    "/sharing-defaults",
    async (req, identity) => settings.updateSharingDefaults(identity, req.body),
    "SharingDefaultsWrite",
  );
  route("get", "/sharing/sessions", async (req, identity) =>
    sharing.listOwned(identity, req.query),
  );
  route("get", "/sessions/:id/sharing", async (req, identity) =>
    sharing.getSharing(identity, uuid(req.params.id)),
  );
  route(
    "put",
    "/sessions/:id/sharing",
    async (req, identity) =>
      sharing.putSharing(identity, uuid(req.params.id), req.body),
    "SessionSharingWrite",
  );
  route(
    "post",
    "/sharing-defaults/apply-existing/preview",
    async (req, identity) => sharing.previewBulk(identity, req.body),
    "SharingSelection",
  );
  route(
    "post",
    "/sharing-defaults/apply-existing",
    async (req, identity) => sharing.applyBulk(identity, req.body),
    "SharingBulkWrite",
  );
  route("get", "/sharing-jobs", async (_req, identity) =>
    sharing.listJobs(identity),
  );
  route("get", "/sharing-jobs/:id", async (req, identity) =>
    sharing.getJob(identity, uuid(req.params.id)),
  );
  route("get", "/layouts", async (_req, identity) =>
    settings.listLayouts(identity),
  );
  route("get", "/layouts/:context", async (req, identity) =>
    settings.getLayout(identity, req.params.context),
  );
  route(
    "put",
    "/layouts/:context",
    async (req, identity) =>
      settings.saveLayout(identity, req.params.context, req.body),
    "LayoutWrite",
  );
  route(
    "post",
    "/layouts/:context/reset",
    async (req, identity) =>
      settings.resetLayout(
        identity,
        req.params.context,
        req.body.expected_revision,
      ),
    "LayoutReset",
  );
  route("get", "/session-groups", async (req, identity) =>
    sessions.listSessionGroups(identity, req.query),
  );
  route("get", "/groups", async (req, identity) => {
    const p = page(req.query);
    return groups.listGroups(identity, p.limit, p.after);
  });
  route(
    "post",
    "/groups",
    async (req, identity) => groups.createGroup(identity, req.body.group_name),
    "GroupCreate",
  );
  route(
    "post",
    "/groups/join-preview",
    async (req, identity) =>
      groups.preview(identity, req.body.invitation_token),
    "JoinPreview",
  );
  route(
    "post",
    "/groups/:id/requests",
    async (req, identity) =>
      groups.join(identity, uuid(req.params.id), req.body.invitation_token),
    "MembershipRequest",
  );
  route(
    "delete",
    "/groups/:id/requests/me",
    async (req, identity) =>
      groups.changeMembership(
        identity,
        uuid(req.params.id),
        (await actor(identity)).user.user_id,
        "withdraw",
        req.body.expected_revision,
      ),
    "ExpectedRevision",
  );
  route("get", "/groups/:id/members", async (req, identity) => {
    const p = page(req.query);
    return groups.listMembers(
      identity,
      uuid(req.params.id),
      "approved",
      p.limit,
      p.after,
    );
  });
  route("get", "/groups/:id/requests", async (req, identity) => {
    const p = page(req.query);
    return groups.listMembers(
      identity,
      uuid(req.params.id),
      "pending",
      p.limit,
      p.after,
    );
  });
  route(
    "patch",
    "/groups/:id/members/:user",
    async (req, identity) =>
      groups.changeMembership(
        identity,
        uuid(req.params.id),
        uuid(req.params.user),
        req.body.action,
        req.body.expected_revision,
      ),
    "MembershipReview",
  );
  route(
    "post",
    "/groups/:id/invite",
    async (req, identity) => groups.invite(identity, uuid(req.params.id)),
    "Empty",
  );
  route(
    "post",
    "/groups/:id/leave",
    async (req, identity) =>
      groups.changeMembership(
        identity,
        uuid(req.params.id),
        (await actor(identity)).user.user_id,
        "leave",
        req.body.expected_revision,
      ),
    "ExpectedRevision",
  );
  route(
    "patch",
    "/groups/:id",
    async (req, identity) =>
      groups.renameGroup(identity, uuid(req.params.id), req.body.group_name),
    "GroupCreate",
  );
  route(
    "post",
    "/groups/:id/head-coach-transfer",
    async (req, identity) =>
      groups.transfer(
        identity,
        uuid(req.params.id),
        uuid(req.body.new_head_coach_user_id),
      ),
    "HeadCoachTransfer",
  );
  route("get", "/surfers", async (req, identity) =>
    sessions.listSurfers(identity, req.query),
  );
  route("get", "/sessions", async (req, identity) =>
    sessions.listSessions(identity, req.query),
  );
  route("get", "/sessions/:id", async (req, identity) =>
    sessions.getSession(identity, uuid(req.params.id)),
  );
  route("get", "/sessions/:id/latest", async (req, identity) =>
    telemetry.latest(identity, uuid(req.params.id)),
  );
  route("get", "/sessions/:id/samples", async (req, identity) =>
    telemetry.rawSamples(identity, uuid(req.params.id), req.query),
  );
  route("get", "/sessions/:id/series", async (req, identity) =>
    telemetry.series(identity, uuid(req.params.id), req.query),
  );
  route("get", "/live/snapshot", async (req, identity) =>
    telemetry.snapshot(identity, telemetry.selection(req.query)),
  );
  route("get", "/live/events", liveEvents);
  route("get", "/history/snapshot", async (req, identity) =>
    historySnapshot(identity, req.query),
  );
  route("get", "/history/manifest", async (req, identity) =>
    historyManifest(identity, req.query),
  );
  route("get", "/history/step", async (req, identity) =>
    historyStep(identity, req.query),
  );
  route("get", "/history/events", async (req, identity, res) =>
    liveEvents(req, identity, res, true),
  );
  route(
    "patch",
    "/sessions/:id",
    async (req, identity) =>
      sessions.renameSession(
        identity,
        uuid(req.params.id),
        req.body.display_name,
      ),
    "SessionRename",
  );

  // Phase 1 sends invalidations, never an unauthorised cached payload. Every
  // connection/reconnect requires authoritative paginated REST reads, so missed
  // notifications cannot lose membership state. Telemetry streaming is Phase 4.
  route("get", "/groups/events", async (req, identity, res) => {
    await actor(identity);
    res.set({ "Content-Type": "text/event-stream", "X-Accel-Buffering": "no" });
    res.flushHeaders();
    res.write("retry: 2000\n\n");
    let closed = false;
    let timer: NodeJS.Timeout | undefined;
    const close = () => {
      closed = true;
      clearTimeout(timer);
      res.end();
    };
    const end = setTimeout(close, 45_000);
    res.on("close", () => {
      clearTimeout(end);
      clearTimeout(timer);
      closed = true;
    });
    const send = async () => {
      try {
        const refreshed = await identify(req.headers.authorization);
        await actor(refreshed);
        if (closed) return;
        if (
          !res.write(`id: ${randomUUID()}\nevent: sync_required\ndata: {}\n\n`)
        ) {
          close();
          return;
        }
        timer = setTimeout(() => {
          void send();
        }, 5000);
      } catch {
        if (!closed) {
          res.write("event: access_revoked\ndata: {}\n\n");
          close();
        }
      }
    };
    void send();
    return undefined;
  });
  app.use("/api/v1", router);
  app.use((_req, _res, next) =>
    next(new ApiError(404, "NOT_FOUND", "This resource is unavailable.")),
  );
  app.use(
    (error: unknown, _req: Request, res: Response, _next: NextFunction) => {
      if (res.headersSent) {
        res.end();
        return;
      }
      let failure =
        error instanceof ApiError
          ? error
          : new ApiError(
              500,
              "INTERNAL_ERROR",
              "Something went wrong. Please retry.",
            );
      if (
        error &&
        typeof error === "object" &&
        "type" in error &&
        ["entity.parse.failed", "entity.too.large"].includes(String(error.type))
      )
        failure = new ApiError(
          422,
          "INVALID_INPUT",
          "Send a valid JSON object within this route's size limit.",
        );
      if (failure.status === 500)
        console.error({
          request_id: res.locals.requestId,
          event: "API_FAILURE",
        });
      res.status(failure.status).json({
        code: failure.code,
        message: failure.message,
        request_id: res.locals.requestId,
      });
    },
  );
  return app;
}
