# Controller integration contract — proposed v1

Status: **v1 local prototype; initial hardware checks underway, production disconnected**. This is the shared handoff between the
Android Pi hub and the Firebase backend. User decisions below supersede the
older gesture/session behavior. Proposed defaults are the local implementation
baseline after the user's instruction to proceed without hardware;
teammate/physical verification remains pending. Payload shapes are in
[controller.schema.json](controller.schema.json); sensor fields remain in
[dashboard.schema.json](dashboard.schema.json). Collection locations and access
rules remain owned by the [backend guide](../cloud/README.md#proposed-collections-and-controller-boundary).

## Confirmed behavior

- A side **tap starts recording**; another side **tap stops recording**.
- A side **swipe switches HUD windows**. It never starts/stops a recording or
  changes its session ID. Keep the existing page order and source availability.
- The top recording sign follows actual local recording state. It is on only
  after local session creation commits; it turns off after a committed stop.
  It does not represent Wi-Fi, cloud synchronization or glasses connectivity.
- The Pi saves telemetry only while recording is on. The HUD/sensor connection
  state is separate; displaying a value does not imply it was recorded.
- Recording works offline. Wi-Fi/internet loss does not end the session. Store
  records durably on the Pi, then upload automatically once the backend is
  reachable. Keep unacknowledged data through disconnects and restarts.
- IDs remain stable across retries. Use Firebase-backed application UUIDs for
  owners, and UUIDs for sessions, samples and logs. Use UTC timestamps.

## Proposed local lifecycle

| State/event | Required result |
| --- | --- |
| OFF + tap | Allocate a new session UUID; commit owner, start time and upload intent locally; then show recording ON. |
| ON + sample callback | In one serialized recording generation, assign ID and Pi reception time once; durably append the original sample and queue its upload. |
| ON + tap | Serialize against callbacks, close the capture boundary, commit `ended_at` and an end intent locally; then show OFF. |
| Any state + swipe | Change HUD window only. |
| ON + Wi-Fi/glasses/sensor loss | Keep the recording state; other sensors continue. Show source/transport status independently. |
| OFF + sample callback | Do not append session telemetry, including callbacks queued from an older recording generation. |
| OFF + pending uploads | Keep syncing the stopped session; recording stays OFF. |
| Restart | Recover the durable queue before starting workers; proposed default is recording OFF, never an automatic new session. |

**Proposed default:** Start after Stop creates a new session, rather than resuming
the ended session. Stop is immediate; the former long-tap/confirmation flow must
not intercept it. Reserve long-tap for no recording action until explicitly
assigned. Serialize/debounce SDK gesture delivery using monotonic time; confirm
the interval and physical gesture sequence on the glasses. A duplicated callback
must not immediately undo a tap. A swipe must not synthesize a tap.

Proposed crash recovery: retain the interrupted session's UUID and samples, mark
it locally as interrupted, and close it at its last durable sample reception
time (or its start time if empty). Queue an end with `process_interrupted` and
an explanatory log. Never fabricate samples for the downtime. The next tap
creates a new session. Confirm this policy with the Pi teammate; the last sample
is a recovery boundary, not a measured time of power failure.

The indicator must never stay ON after disk-write failure. Proposed storage
policy: stop capture with an explicit local error, retain all unacknowledged
records and reserved space for the stop/error journal; do not silently evict data
or continue presenting a successful recording. Choose and test capacity/retention
limits on the actual Pi. Do not block sensor/HUD callbacks on network requests.

## Durable recording and synchronization

Use one Android-local transactional database (9C: native SQLite) for sessions,
samples and upload intents. Local persistence and the upload queue must commit
together. An in-memory list, `sessionNumber`, Activity state or Android logcat is
not the recording. The application recording worker owns persistence, fed by
the acquisition service independently of Activity recreation. Live, replay and
synthetic input must stay distinct; do not switch input mode within a recording.
Synthetic tests use isolated fixtures
and explicit provenance, and are never uploaded as real rider measurements.

1. Persist immutable session creation before samples. Capture can proceed before
   any network acknowledgment; queued operations remain bound to their original
   surfer even after account switching.
2. A single upload worker per local queue retries existing IDs and payloads.
   Re-establish authentication, upload/acknowledge creation, then send pending
   batches and the end operation. End may arrive before all batches: it closes
   capture, not ingestion. An old session can finish uploading while a new one
   records.
3. After Wi-Fi returns, attempt upload immediately; Wi-Fi alone is not proof of
   internet access. Use bounded exponential backoff with jitter for unreachable
   service, timeouts, 429 and 5xx; respect `Retry-After`. A bounded worker must
   survive process restart without creating a second active upload loop.
4. Delete/mark synchronized **only the IDs explicitly acknowledged after server
   commit**, in a local transaction. A timeout after server commit means retry
   the same request. A socket write or HTTP response without a valid receipt is
   not an acknowledgment. The 9D default consumes acknowledged local payloads
   and fully synchronized ended metadata atomically, releasing local capacity;
   the dashboard retains cloud history. Unacknowledged rows are never evicted.
5. On 401 refresh/re-authenticate as the original owner. On 403 stop that owner's
   uploads and retain data. On 409/422 quarantine the conflicting/invalid request,
   report it and retain its data; avoid an infinite immediate retry loop. Other
   valid sessions may continue. Never relabel old data to the newly signed-in user.

Persist a batch's ID, stream, ordered sample list and body before first sending
it. Retry the exact semantic content. A changed grouping uses a new batch ID but
keeps all original sample IDs. No duplicate IDs are allowed within a batch.
Proposed limits: **1–50 samples in one stream, 128 KiB total request body**;
individual logs retain the existing 32 KiB limit. Limits are enforced at runtime
in addition to JSON Schema. Backlog size, available disk and upload errors must
be inspectable on the Pi without exposing credentials.

## Proposed REST operations

These routes are **implemented only in the local demo emulators** in checkpoint
9B. They are absent from production and unrelated emulator projects. All use the
existing authenticated backend, never direct Firestore writes. Authentication
must resolve to exactly one permitted surfer before a write. Payloads never
select the owner, sharing list, authorization role or server timestamps.

| Proposed operation under `/api/v1/controller` | Request definition | Acknowledgment |
| --- | --- | --- |
| `PUT /sessions/{session_id}` | `SessionStart` | `SessionAck` with `operation=start` |
| `PUT /sessions/{session_id}/end` | `SessionEnd` | `SessionAck` with `operation=end` |
| `POST /sessions/{session_id}/samples` | `SampleBatch` | `SampleBatchAck` |

The local prototype uses the selected surfer's Firebase ID token in the existing
Authorization header. Email verification and the current surfer role are
required on every operation/retry; the application owner UUID comes from the
server mapping. Coach/admin authority cannot upload. No credentials are added to
the Pi or repository in 9B. Surfer sign-in versus dedicated device pairing remains
a production decision; do not extend the emulator gate to production to bypass it.
Checkpoint 9D implements this provisional surfer sign-in for configured debug
builds only, with private Keystore-encrypted tokens and no persisted password.
Queued requests remain bound to their original owner across account changes.

The path/session IDs and each sample's session ID must match. A successful batch
is atomic: all records are accepted or identical existing records, with a receipt
for every submitted ID; no partial success. The receipt partitions IDs into
`accepted_ids` and `existing_ids`, without duplicates/overlap, matching the request
exactly. It binds session, stream and batch ID. A duplicate batch returns its
original receipt and acceptance time, even if the first response was lost.
An ID/body conflict fails the whole operation with 409. Receipt/fingerprint
storage is private and transactional with its data.

The backend derives ownership from authentication on **every request**, including
retries. Admin/coach dashboard authority alone does not grant upload authority.
Never allow an upload to rename a session, change sharing, move a sample between
owners or overwrite content. Session creation calls the existing transactional
sharing initializer exactly once; an identical retry must preserve later owner
edits. End is immutable once accepted, may have zero duration, and cannot precede
start or an already accepted sample. Identical end retries succeed; a different
end time/reason conflicts. Validate the complete batch before any write.

Accept buffered samples after `ended_at` is set when their original reception
time falls within the session's inclusive capture bounds. Reject samples outside
those bounds. Serialize sample/end writes on the session so races cannot admit a
sample beyond the final end. Never rewrite an event time to make it fit. Store
immutable fingerprints using full original timestamp precision; native Firestore
storage precision must not make different retries compare equal.

`received_at` is Pi reception time, assigned once on capture. `started_at` and
`ended_at` are local capture boundaries, not HTTP arrival times. `accepted_at`
on receipts, log `uploaded_at`, and session `last_received_at` use server
acceptance time. Only newly accepted telemetry advances `last_received_at`,
nondecreasingly; identical retries never make an old session look fresh.
`ended_at` says capture stopped, not that every local sample has synchronized.
Network status must never change it. Keep missing fields null and genuine zeros
zero; do not record UI rounding, stale display repeats or synthesized gap samples.

Controller logs will use the existing `LogInput`/`SystemLog` contracts and admin
reader, but log upload authorization/producer attribution needs agreement before
a route is added. Logs without a session remain supported; unknown enum values
are preserved by the [log registry](logs.json) normalization. Diagnostic logs may
exist while recording is OFF; they are distinct from session telemetry. A log
upload failure must not prevent telemetry recording or trigger recursive logs.

## Decisions still requiring teammate agreement

| Topic | Proposed/default or open point |
| --- | --- |
| Pi authentication | Local prototype: verified surfer sign-in. Before production, confirm surfer sign-in or trusted per-device pairing/assignment, refresh/revocation, shared-Pi switching and offline ownership. No service-account key in the app. |
| New tap after Stop | Proposed new session UUID; no resume of a closed recording. |
| Crash/power loss | Proposed OFF at restart and interrupted end at last durable sample; verify journal recovery and retained queue. |
| Local storage | Native SQLite retains pending data; 9D consumes acknowledged payloads transactionally and keeps cloud history. Verify real capacity/power-loss behavior and native runtime on the Pi. |
| Gesture delivery | Confirm SDK physical tap/swipe mapping and debounce using wearer tests; older active tap/long-tap behavior changes. |
| Sensor fields | Confirm `heading_deg` reference/mounting, heel/trim signs, integer `cog_deg` compatibility and unavailable BPM representation. Do not silently round or rename fields to fit. |
| Motion | Confirm per-event timing, source clock and units for vectors; nullable nanosecond clock remains a decimal string. |
| Clock changes | 9C anchors reception UTC at Start and advances by Android elapsed realtime; verify synchronization/timing and agree future tolerance. Wall-clock changes do not reorder a recording. |
| Logs | Agree producer identity, component registry and controller log upload permissions. |
| Sharing while fully offline | Proposed defaults are copied at first server creation acceptance, since the Pi cannot know the authoritative list at offline tap time. Confirm expected behavior. |

## Incremental implementation and acceptance

Work on `Linoy/controller-integration`, branched from dashboard checkpoint
`f249bc3`. `Linoy/dashboard` remains the return point for web/UI improvements;
integrate shared changes deliberately when returning. Commit each checkpoint and
stop for review. Software implementation status is below; the
[hub verification](../raspberry_pi_hub/README.md#verification) owns hardware
results and remaining limits.

1. **9A — committed:** review this contract, shared schemas and synthetic
   offline exchange. Contract tests establish payload shapes, not durability or
   authorization.
2. **9B — implemented locally:** use verified surfer authentication for the
   emulator prototype, with idempotent start/end/sample operations and receipts. Verify
   owner isolation, immutable retries/conflicts, sharing preservation, end/sample
   races and late buffered uploads. Keep production/controller connection off.
3. **9C — implemented locally:** tap toggle and recording sign, serialized
   capture, durable SQLite journal/outbox and restart policy. JVM tests cover
   OFF/stale rejection, swipe identity preservation, rollback, capacity/failures
   and reopen/recovery. Initial native SQLite/UI checks are recorded in the hub
   guide; power-loss and full Activity/service lifecycle verification are pending. The
   [hub guide](../raspberry_pi_hub/README.md#local-recording-and-pending-uploads)
   owns temporary owner configuration and current implementation limits.
4. **9D — implemented locally:** authenticated emulator replay with immutable
   persisted request bodies, exact receipt validation, token refresh, account
   isolation, held requests and restart-safe retry delays. JVM and Kotlin/Firebase
   checks cover offline Stop, response loss after commit, queue reopen, uploads
   after server end and account switching. Initial Android Keystore checks are
   recorded in the hub guide; native background job scheduling and actual Wi-Fi
   timing remain pending device verification.
5. **9E — in progress, real end-to-end review:** initial native storage,
   wearer-gesture, local live sensor and direct Wi-Fi upload checks are recorded
   in the hub guide. Full reconciliation and physical interruption/load checks
   remain pending. Wearer gestures and physical sensor readings
   reach the existing dashboard; compare local/cloud counts, gaps and identifiers.
   Exercise four-surfer live views/logs and prolonged interruptions with measured
   queue sizes and latency. Production deployment requires its separate review.

The [synthetic exchange](fixtures/controller-offline.json) shows creation,
samples, stop while offline, then server acknowledgments after reconnection. It
also includes a log for a future authorized log path. It is documentation/test
input, not an uploader or hardware evidence. Record actual verification results
in the component guide that owns them. Web/UI improvements remain planned work
after the integration checkpoints; they are not replaced by this branch.
