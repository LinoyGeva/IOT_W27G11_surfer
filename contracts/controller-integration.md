# Controller integration contract — implemented local v1

Status: **implemented for demo emulators and explicitly configured online
projects, using Wi-Fi without an ADB transport dependency**. This contract
describes the Android Pi hub and Firebase backend, reviewed on 2026-12-15.
Remaining teammate decisions and hardware checks are identified explicitly below;
implemented behavior is not labeled as a future proposal. Payload shapes are in
[controller.schema.json](controller.schema.json); sensor fields remain in
[dashboard.schema.json](dashboard.schema.json). Collection locations and access
rules are owned by the [current Firestore database design](firestore.md).
Run commands belong to the [backend guide](../cloud/README.md), and hardware
results/limitations to the [hub verification](../raspberry_pi_hub/README.md#verification).

## Confirmed behavior

- A side **tap starts recording**; another side **tap pauses capture**. While
  still signed in, tapping again resumes the same session UUID and start time.
  Swiping while paused, or **End session** next to Sign out, finalizes it; the
  following tap starts a fresh session. Signing out also ends a paused session.
- A side **swipe switches HUD windows while recording**. Either swipe direction
  **ends a paused session immediately**, without another confirmation. A swipe
  with no open session does nothing. Keep the existing active page order and
  source availability. Ignore gestures during disk/account work and debounce
  taps following a swipe so its tail cannot start a fresh session accidentally.
- The top session sign follows actual local recording state: gray hollow circle
  with no open session, red filled circle only after local creation commits or
  resume succeeds, amber pause bars after pause drains accepted callbacks.
  Final end switches to the gray circle only after its local transaction commits.
  Routine start/paused labels are absent from the glasses HUD; accessibility
  descriptions and PU controls still name the state and actions.
  It does not represent Wi-Fi, cloud synchronization or glasses connectivity.
- The Pi saves telemetry only while recording is on. The HUD/sensor connection
  state is separate; displaying a value does not imply it was recorded.
- Recording works offline. Wi-Fi/internet loss does not end the session. Store
  records durably on the Pi, then upload automatically once the backend is
  reachable. Keep unacknowledged data through disconnects and restarts.
- IDs remain stable across retries. Use Firebase-backed application UUIDs for
  owners, and UUIDs for sessions, samples and logs. Use UTC timestamps.

## Local recording lifecycle

| State/event | Required result |
| --- | --- |
| No open session + tap | Allocate a new session UUID; commit owner, start time and upload intent locally; then show recording ON. |
| Paused session + tap | Resume capture with the original owner, UUID and UTC/monotonic clock anchor; durably queue Recording status; show ON after the worker accepts resume. |
| ON + sample callback | In one serialized recording generation, assign ID and Pi reception time once; durably append the original sample and queue its upload. |
| ON + tap | Close the capture boundary and drain accepted callbacks, then show OFF. Retain the open session; durably queue Paused status; do not set `ended_at` or queue an end. |
| Open or paused session + confirmed End session | Drain accepted callbacks, commit immutable `ended_at` and an end intent, then clear the open session. |
| Paused session + swipe (either direction) | Commit the final end and end upload intent without another confirmation, then clear the open session; next tap creates a fresh UUID. |
| Paused session + Sign out | Commit the final end before clearing authentication; retain the original owner and queued data. |
| Successful explicit sign-in | Finish any paused session before unlocking Start. The next Start creates a new UUID, including when signing in as the same surfer. |
| Failed/canceled sign-in | Keep the prior account and paused session. Show a retryable error in the popup; only a verified surfer connection closes it automatically. |
| ON + swipe | Change HUD window only; retain session UUID and recording state. |
| No open session + swipe | Do nothing; ignore an immediate trailing tap using the gesture debounce. |
| ON + Wi-Fi/glasses/sensor loss | Keep the recording state; other sensors continue. Show source/transport status independently. |
| OFF + sample callback | Do not append session telemetry, including callbacks queued from an older recording generation. |
| OFF + pending uploads | Keep syncing retained session data; capture stays OFF. |
| Restart | Recover the durable queue before capture; recording stays OFF, never an automatic new session. |

Pause keeps the session open in the backend (`ended_at: null`). New controller
Starts declare `state_tracking: true`, and successful pause/resume commit a durable
`PUT /controller/sessions/{id}/state` intent before acknowledging the control.
Payload: `contract_version`, `session_id`, increasing per-session `state_sequence`,
`state` (`paused` or `recording`) and original UTC `changed_at` derived from the
session's monotonic anchor. See [wire schemas](controller.schema.json). No fabricated
samples fill pauses; elapsed session interval still includes them. Only final End
creates the immutable `user_stop` operation.

The queue prioritizes Start and status ahead of unprepared sensor batches. It keeps
only the latest unsent state per session, while an already prepared HTTP request
keeps its exact ID/body until acknowledged. Sequence gaps are expected after
coalescing. This bounds offline status backlog while preserving retries and samples.
End supersedes unsent status; recovery/fault ends cannot precede the last durable
status change or sensor sample.

The backend checks owner/device scope for every state request and retry. A receipt
at `sessions/{id}/controller_states/{state_sequence}` binds the sequence to the
immutable payload; identical retry returns the original acceptance time and
conflicting content is rejected. Older out-of-order states may be acknowledged
without replacing the newest state. A completed session always remains Ended.
Status writes never advance telemetry `last_received_at`, change ownership or
reinitialize sharing. Server fields and receipt paths are owned by the
[Firestore design](firestore.md).

With backend connectivity, the coach's authorized live snapshot/SSE refresh shows
Recording/Paused explicitly; chart freeze does not freeze the controller status.
Offline changes become visible after upload. The UI labels this as last confirmed
status and retains last measured values. Older controllers/sessions without state
tracking show Status unknown; stale/missing data is never treated as proof of Pause.
The account popup blocks gestures while open and cannot be dismissed during a
sign-in request. Its errors distinguish account mismatch, email verification,
surfer role and connectivity. Passwords are cleared on error/dismissal.

Glasses long-tap has no recording action. Gesture handling uses monotonic
time and a 350 ms tap debounce after a tap or swipe; busy recording/account
operations block side input. Earlier start/end wearer evidence is historical;
the revised pause/resume sequence still requires a physical Pi/glasses check.

Implemented restart recovery: retain the interrupted session's UUID and samples, mark
it locally as interrupted, and close it at its last durable sample reception
time (or its start time if empty). Queue an end with `process_interrupted`.
No explanatory controller log is currently queued. Never fabricate samples for
the downtime. The next tap creates a new session. Actual power-loss verification
remains pending; the last sample is a recovery boundary, not a measured time of
power failure.

The indicator must never stay ON after disk-write failure. Implemented storage
policy: stop capture with an explicit local error, retain all unacknowledged
records and reserved space for the stop/error journal; do not silently evict data
or continue presenting a successful recording. Configured budgets are owned by
[Parameters](../Parameters/README.md); sustained capacity and physical power-loss
checks remain pending. Sensor/HUD callbacks do not wait for network requests.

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
3. Network availability wakes the uploader and clears transient retry delays;
   it is not proof that the backend is reachable. Unreachable service, timeouts,
   429 and 5xx use bounded exponential backoff with jitter and persisted
   `Retry-After` deadlines. A persisted network-constrained Android job also
   schedules background passes. Android may defer execution; immediate delivery
   after process restart/reboot is not a verified guarantee.
4. Delete/mark synchronized **only the IDs explicitly acknowledged after server
   commit**, in a local transaction. A timeout after server commit means retry
   the same request. A socket write or HTTP response without a valid receipt is
   not an acknowledgment. The uploader consumes acknowledged local payloads
   and fully synchronized ended metadata atomically, releasing local capacity;
   the dashboard retains cloud history. Unacknowledged rows are never evicted.
5. On 401 refresh/re-authenticate as the original owner. On 403 stop that owner's
   uploads and retain data. On 409/422 quarantine the conflicting/invalid request,
   report it and retain its data; avoid an infinite immediate retry loop. Other
   valid sessions may continue. Never relabel old data to the newly signed-in user.

Persist a batch's ID, stream, ordered sample list and body before first sending
it. Retry the exact semantic content. A changed grouping uses a new batch ID but
keeps all original sample IDs. No duplicate IDs are allowed within a batch.
Current upload limits: **1–50 samples in one stream, 128 KiB total request body**.
The separate trusted log helper has a 32 KiB input limit; it is not a controller
upload route. Limits are enforced at runtime
in addition to JSON Schema. Backlog size, available disk and upload errors must
be inspectable on the Pi without exposing credentials.

## REST operations

These routes were introduced in the demo emulators in checkpoint 9B. Online
use requires the explicit project gate documented in the
[DB boundary](firestore.md#database-boundary); it is disabled when unconfigured
or mixed with emulator settings. All use the
existing authenticated backend, never direct Firestore writes. Authentication
must resolve to exactly one permitted surfer before a write. Payloads never
select the owner, sharing list, authorization role or server timestamps.

| Operation under `/api/v1/controller` | Request definition | Acknowledgment |
| --- | --- | --- |
| `PUT /sessions/{session_id}` | `SessionStart` | `SessionAck` with `operation=start` |
| `PUT /sessions/{session_id}/end` | `SessionEnd` | `SessionAck` with `operation=end` |
| `POST /sessions/{session_id}/samples` | `SampleBatch` | `SampleBatchAck` |

The uploader uses the selected surfer's Firebase ID token in the existing
Authorization header. Email verification and the current surfer role are
required on every operation/retry; the application owner UUID comes from the
server mapping. Coach/admin authority cannot upload. No service-account key is
placed in the Pi app. The online trial uses verified surfer sign-in; dedicated
device pairing/assignment remains a future policy decision. Private
Keystore-encrypted tokens are supported in configured builds, with no persisted password.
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

`received_at` is Pi application reception time encoded as UTC, assigned once on
capture. Session `time_quality` identifies a calibrated or unverified source. `started_at` and
`ended_at` are local capture boundaries, not HTTP arrival times. `accepted_at`
on receipts, log `uploaded_at`, and session `last_received_at` use server
acceptance time. Only newly accepted telemetry advances `last_received_at`,
nondecreasingly; identical retries never make an old session look fresh.
`ended_at` says capture stopped, not that every local sample has synchronized.
Network status must never change it. Keep missing fields null and genuine zeros
zero; do not record UI rounding, stale display repeats or synthesized gap samples.

### Application clock calibration

`HubApplication` owns one `ControllerClock`, alongside recording and upload.
The serial network worker calibrates at app initialization, on network return
and periodically. `GET /api/v1/controller/time?nonce=<uuid>` returns only
`contract_version: 1`, the request `nonce`, and server UTC `server_time`.
This public, uncached infrastructure endpoint needs no account and reads/writes
no Firestore data. All session operations retain their existing authorization.
Query/reply models are `ClockQuery`/`ClockReply` in the controller schema.

The client uses the configured HTTPS backend (debug HTTP only for emulators),
rejects mismatched/noncanonical replies and slow round trips, and estimates UTC
at the request/response midpoint. Capture then advances UTC with Android
elapsed realtime, including sleep. This is an application clock; it neither
changes Android system time nor requires root, privileged permissions or ADB.
Refresh, timeout and retry limits are owned by [Parameters](../Parameters/README.md).

**Live Start works offline, including after reboot without calibration.** A
cached signed-in surfer (or configured capture-only owner) and available storage
are still required. If calibration is valid, Start uses application UTC and
`time_quality: network_calibrated`. Otherwise it uses the Pi's system date and
`time_quality: device_unverified`; the PU and dashboard show **Time unverified**.
The backend stores the reported provenance, not a proof of clock accuracy.
Missing quality from legacy producers is read as `unknown`, never upgraded to
calibrated automatically. This optional Start field is part of the immutable
request fingerprint; changing quality under an existing ID conflicts.

Mock input stays separate. Cache reuse requires the same backend, Android
boot count and nondecreasing elapsed clock. If boot identity cannot be read,
calibration works for the running process but is not cached for reuse.
After reboot, cached calibration is rejected, but recording remains available
with unverified Pi time. An unavailable refresh retains a valid same-boot
calibration when one exists.

Each session freezes its UTC/monotonic anchor at creation. Later calibration
changes affect only future sessions, never existing samples, paused-session
resume, buffered uploads or the final end. An unverified session stays
unverified even when Wi-Fi returns; Start/sample/end IDs and payloads remain
unchanged for upload and retries. A later session can use calibrated time.
Local SQLite adds a nullable `recordings.time_quality` column without editing
legacy outbox/request bodies. The dashboard labels session dates as unverified
and omits exact live sample-age claims for `device_unverified`; it does not
bypass the existing freshness/availability rules or invent fresh readings.

HTTPS certificate checks remain enabled. If Android's date is so far wrong
that TLS fails, capture still works locally with unverified time; calibration
and upload wait until the OS date/network permits HTTPS. The OS may need an
approximate date through device setup/working network time.
This app-level calibration does not repair Android's NTP service or provide a
hardware RTC. Network round-trip bounds are not a measured sensor-clock accuracy.
If power is lost before any calibration, the true calendar date cannot be
reconstructed from relative timings alone. The chosen fallback is to upload
the original Pi date marked unverified, rather than discard or block recording.

Controller logs will use the existing `LogInput`/`SystemLog` contracts and admin
reader, but log upload authorization/producer attribution needs agreement before
a route is added. Logs without a session remain supported; unknown enum values
are preserved by the [log registry](logs.json) normalization. Diagnostic logs may
exist while recording is OFF; they are distinct from session telemetry. A log
upload failure must not prevent telemetry recording or trigger recursive logs.

## Transport and local configuration

The current physical Pi connects over ordinary Wi-Fi to the Mac's explicit IPv4
address, through the restricted [development gateway](../cloud/README.md#direct-wi-fi-to-local-emulators).
ADB is needed only for development installation/control, not recording or
uploads; direct Wi-Fi operation was checked with ADB disconnected. Loopback with
ADB reverse remains an optional development shortcut. The Mac is still the
emulator server. The intended deployed HTTPS backend removes that dependency;
online configuration now connects directly to the deployed HTTPS backend and
Google Auth. It does not use the Mac, ADB forwarding or local emulators.

Debug `controllerHost` is empty by default. A separate `firebaseConfig` build
property loads public online client settings; the two modes cannot be combined.
With neither mode configured, sync is disabled. Changing the endpoint requires
a rebuild and sign-in to the new endpoint because tokens are endpoint-scoped.
Keystore-encrypted ID/refresh tokens stay private; passwords are not saved.
The authenticated account supplies the recording owner. With no signed-in
account, the configured `recordingOwnerId` may permit local live recording, but
uploads wait for sign-in as that same owner. Synthetic recording uses a separate
local owner and is never uploaded. The [hub guide](../raspberry_pi_hub/README.md#emulator-synchronization)
owns operational commands and retry/hold UI details.

## Implementation limits and remaining review

| Topic | Current implementation and remaining review |
| --- | --- |
| Pi authentication | Emulator and online modes use verified surfer sign-in, backend UUID mapping and endpoint-scoped encrypted tokens. Dedicated per-device pairing/assignment remains future work. No service-account key in the app. |
| New tap after Stop | Implemented new session UUID; no resume of a closed recording. |
| Crash/power loss | Implemented OFF at restart and interrupted end at last durable sample; actual power-loss testing remains pending. |
| Local storage | Native SQLite retains pending data; acknowledged payloads are consumed transactionally while cloud history remains. Native checks and remaining sustained-capacity/power-loss verification are recorded in the hub guide. |
| Gesture delivery | Controlled physical tap/swipe/tap passed; optical agreement and exhaustive gesture/debounce cases remain pending. |
| Sensor fields | Confirm `heading_deg` reference/mounting, heel/trim signs, integer `cog_deg` compatibility and unavailable BPM representation. Do not silently round or rename fields to fit. |
| Motion | Live acquisition is not connected. Confirm timing/source clock/units; current latest reading uses one whole event, not independent vector clocks. See the DB design's reader limits. |
| Clock changes | App UTC is calibrated over the backend time endpoint and anchored at Start. Verify long offline drift, sleep/reboot and physical sensor timing; wall-clock changes do not reorder a recording. |
| Logs | Agree producer identity, component registry and controller log upload permissions. |
| Sharing while fully offline | Defaults are copied at first server creation acceptance, since the Pi cannot know the authoritative list at offline tap time. No createTime/versioned-default resolver exists. Confirm this behavior with the teammate. |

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
   races and late buffered uploads. Online opt-in is introduced separately in 9F.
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
6. **9F — online configuration:** explicit project-bound backend uploads, pinned
   HTTPS hub endpoints, Google Auth and configurable function region. The
   [backend guide](../cloud/README.md#online-deployment) records deployment status;
   the [hub verification](../raspberry_pi_hub/README.md#verification) owns actual
   hardware readback and remaining checks. Deployment alone does not prove live
   sensor delivery or browser rendering.

The [synthetic exchange](fixtures/controller-offline.json) shows creation,
samples, stop while offline, then server acknowledgments after reconnection. It
also includes a log for a future authorized log path. It is documentation/test
input, not an uploader or hardware evidence. Record actual verification results
in the component guide that owns them. Web/UI improvements remain planned work
after the integration checkpoints; they are not replaced by this branch.

## Phone-assigned controller authorization

The [controller account contract](controller-accounts.md) adds signed device-scoped authorization without copying the dashboard Firebase credentials. Manual original-owner authentication remains supported for legacy unbound queue records; stored surfer UUIDs alone cannot authorize them. Session/sample payload and retry rules remain unchanged.

## Pause/resume visibility verification (2026-12-28)

This checkpoint passes 100 isolated backend emulator tests, 162 dashboard tests,
25 contract schema tests and 142 JVM tests (one optional integration test skipped).
The 13 checks discovered from `Unit Tests/session_button/` remain registered in
the hub Gradle test source set. Debug/release/test APKs and the Firebase bundle
build, and Flutter analysis is clean.

Backend/Hosting were published before replacing the idle, privately backed-up Pi
app. Actual SQLite migration adds state columns without removing data. The user
confirmed coach Recording and Paused, then same-session Resume back to Recording.
Firestore retains the open Paused state without setting ended_at; private receipts
confirm Paused → Recording → Paused, and final End stores Ended/ended_at. The test
finished with no open local session or pending uploads. Existing HR samples were
retained; status/end writes did not fabricate telemetry freshness.

A physical Wi-Fi outage was not injected in this checkpoint. Offline queue
coalescing/reopen, exact prepared-request retry and recovery boundaries have SQLite
coverage; delayed/out-of-order/conflicting status and ended-session protection have
emulator coverage. These are distinct from measured physical outage latency.
