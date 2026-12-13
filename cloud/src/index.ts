import { onRequest } from "firebase-functions/v2/https";
import { onDocumentCreated } from "firebase-functions/v2/firestore";
import { createApp } from "./app";
import { runSharingJob } from "./sharing";
import { clearMembershipSharing } from "./cleanup";

export const api = onRequest(
  {
    region: "europe-west1",
    timeoutSeconds: 60,
    maxInstances: 5,
    invoker: "public",
  },
  createApp(),
);
export const membershipSharingCleanup = onDocumentCreated(
  {
    document: "cleanup_jobs/{jobId}",
    region: "europe-west1",
    retry: true,
    timeoutSeconds: 540,
    maxInstances: 2,
  },
  async (event) => {
    await clearMembershipSharing(event.params.jobId);
  },
);

export const sessionSharingBulk = onDocumentCreated(
  {
    document: "sharing_jobs/{jobId}",
    region: "europe-west1",
    retry: true,
    timeoutSeconds: 540,
    maxInstances: 2,
  },
  async (event) => {
    if (event.data?.get("status") === "pending")
      await runSharingJob(event.params.jobId);
  },
);
