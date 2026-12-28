# AeroVision logging catalogue and recording policy

Reviewed against implementation: 2026-12-28. This document owns event meaning,
classification and the proposed controller logging policy. [Firestore design](firestore.md#logs)
owns paths/fields; [logs.json](logs.json) owns the implemented filter registry.
**Implemented** below means the code writes it today. **Proposed** means it is not
being uploaded yet. This phase documents controller logging; it does not add a Pi
log uploader or fabricate missing historical events.

## What is saved today

| Material | Where it lives | When created | Visible in dashboard logs? |
| --- | --- | --- | --- |
| Dashboard audit events | Firestore `system_logs` | Successful audited write commits | Yes, admins only; all groups and sessionless records |
| Trusted structured log input | Firestore `system_logs` | Explicit internal `acceptLog` call | Yes; helper exists, but no Pi/client upload route calls it |
| HR, Atlas and glasses motion measurements | Session sample subcollections | Recording is active and a valid sample is accepted by backend | In graphs/data views, not system-log rows |
| Session start/end and sharing state | Session documents/private ingestion receipts | Accepted controller operations | Session views; start/end are not currently separate system-log events |
| Pi source connection/status and individual received HR/Atlas values | Android Logcat, tag `AeroVisionLive`, INFO | Sensor-service status changes; valid live samples while recording | No: ring-buffer diagnostics, not Firestore |
| Read-only GPIO/kernel probe report | Pi private report file and `AeroVisionPhysicalProbe` Logcat tag | Explicit diagnostic test only | No |
| Backend HTTP/platform failures | Cloud Functions runtime/Cloud Logging | Platform/runtime output; API emits `API_FAILURE` on HTTP500 | Not automatically copied into `system_logs` |
| Local pending sensor uploads | Pi SQLite outbox | Recording, including while offline | Not cloud-visible until accepted; not a diagnostic log queue |
| Synthetic review logs | Demo emulator/local test fixtures, or explicit trusted seed tools | Only when a seed/test is run | Visible only in the environment that was seeded; not proof of real hardware |

A Wi-Fi connection is not proof of internet/backend access. A successful local
save is not proof of upload. An empty dashboard log table does not mean the Pi
has no Logcat messages or that sensor data is absent. Existing Pi diagnostic
text uses Android wall-clock time; recording UTC can use the separately calibrated
controller clock, so raw Logcat time is not a replacement for recording time quality.

## Implemented audit catalogue

All entries below currently use producer `dashboard-api`, component `OTHER`,
level `INFO`, message equal to the literal event code, and context containing
`actor_id` plus operation-specific UUIDs/counts. They have `session_id: null`,
even when context contains a session UUID. Therefore the current one-session
log filter does not find those audit records by context.session_id.

| Category | Exact event code | Appears when | What it says / useful context |
| --- | --- | --- | --- |
| Groups | `GROUP_CREATED` | Group creation commits | Actor created group; `group_id` |
| Membership | `MEMBERSHIP_REQUESTED` | Membership request commits | Actor requested membership; group/user details |
| Membership | `MEMBERSHIP_APPROVE` | Approval commits | Actor approved target; `group_id`, `target_id` |
| Membership | `MEMBERSHIP_REJECT` | Rejection commits | Actor rejected target; group/target UUIDs |
| Membership | `MEMBERSHIP_REMOVE` | Removal commits | Actor removed target; group/target UUIDs |
| Membership | `MEMBERSHIP_WITHDRAW` | Withdrawal commits | Actor withdrew request; group/target UUIDs |
| Membership | `MEMBERSHIP_LEAVE` | Leaving a group commits | Actor left an approved membership |
| Groups | `HEAD_COACH_TRANSFERRED` | Head-coach transfer commits | Group and replacement head-coach identity |
| Sessions | `SESSION_RENAMED` | Owner rename commits | `session_id`; not a start/end event |
| Sharing | `SESSION_SHARING_CHANGED` | Session sharing edit commits | Owner/session and sharing revision/details |
| Sharing | `SHARING_DEFAULTS_CHANGED` | New-session defaults update commits | Owner and default-sharing revision/details |
| Sharing | `BULK_SHARING_REQUESTED` | Bulk sharing job is accepted | Owner/job and requested target information |
| Sharing | `BULK_SHARING_COMPLETED` | Bulk sharing job reaches completion | Owner/job and result counts |
| Dashboard | `LAYOUT_SAVED` | Layout save commits | Actor, screen context and layout information |
| Dashboard | `LAYOUT_RESET` | Layout reset commits | Actor and screen context |

Audit rows are written in the same transaction as their associated action; a
failed transaction does not produce a success row. Retried idempotent actions
may return without writing another audit when no state change occurs. Account
sign-in, Pi account handover, session pause/resume, Wi-Fi changes, sensor errors,
clock calibration and local queue failures do **not** currently emit these
structured Firestore logs. Admin provisioning also does not add an audit row.

## Levels and components

Implemented levels: DEBUG (diagnostic detail), INFO (normal transitions), WARN
(recoverable degradation), ERROR (failed operation requiring attention), UNKNOWN
(unrecognized producer value). UNKNOWN is a fallback, not a severity above ERROR.
Unfamiliar level/component values are preserved in original-value context.

Implemented components: HUB, MAVERICK, VAKAROS_ATLAS, GARMIN_HRM, SESSION, STORAGE,
CLOUD_UPLOAD and OTHER. The registry is still marked pending controller agreement.
Use event-code prefixes to distinguish Wi-Fi, clock and account events within HUB;
do not silently introduce unsupported filter values.

## Proposed controller event catalogue — not yet uploaded

One event per meaningful transition, not one event per poll/measurement. A sample
stream becoming quiet is distinct from the Bluetooth transport disconnecting.
Messages below are examples of user-readable wording, not current stored text.

| Type | Proposed code / level | Component | Trigger and message | Session association |
| --- | --- | --- | --- | --- |
| Lifecycle | `HUB_STARTED` INFO | HUB | App starts: “Controller ready”; firmware/app version | null |
| Session | `SESSION_STARTED` INFO | SESSION | Durable new-session start succeeds: “Recording started” | new session |
| Session | `SESSION_PAUSED` INFO | SESSION | Pause succeeds: “Recording paused”; same ID retained | current |
| Session | `SESSION_RESUMED` INFO | SESSION | Resume succeeds: “Recording resumed”; same ID retained | current |
| Session | `SESSION_ENDED` INFO | SESSION | Durable end succeeds: “Session saved locally”; upload status separate | ended session |
| Recovery | `SESSION_RECOVERED` WARN | SESSION | Interrupted local recording recovered after restart; reason and retained counts | recovered |
| Validation | `SESSION_START_REJECTED` WARN | SESSION | Cannot start: missing surfer, unfinished setup, storage problem; safe reason code | null/current if known |
| Connection | `DEVICE_SEARCH_STARTED` DEBUG | Corresponding device | Actual scan/retry begins; attempt counter | current or null |
| Connection | `DEVICE_CONNECTED` INFO | Corresponding device | Transport/profile ready; capability versus data readiness explicit | current or null |
| Connection | `DEVICE_DISCONNECTED` WARN | Corresponding device | Connected source lost; recording continues with available sensors | current or null |
| Connection | `DEVICE_RETRY_SCHEDULED` DEBUG | Corresponding device | Backoff changes; bounded attempt/delay context | current or null |
| Data quality | `SOURCE_STALE` WARN / `SOURCE_RECOVERED` INFO | Corresponding device | Fresh→stale or stale→fresh; no repeated warning every tick | current or null |
| Parsing | `SAMPLE_REJECTED` WARN | Corresponding device | Invalid packet/schema; reason and aggregated count, not raw payload | current |
| Network | `WIFI_CONNECTED` INFO / `WIFI_DISCONNECTED` WARN | HUB | Association changes; says whether live upload may be unavailable | current or null |
| Upload | `UPLOAD_OFFLINE` WARN / `UPLOAD_RECOVERED` INFO | CLOUD_UPLOAD | Backend route lost/restored; report backlog count, not each retry | current or null |
| Upload | `UPLOAD_REJECTED` ERROR | CLOUD_UPLOAD | Nonretryable authorization/content failure; HTTP/safe code, data retained | affected session |
| Time | `CLOCK_CALIBRATED` INFO | HUB | Trusted network UTC anchor accepted; method/quality, not Android timezone change | null |
| Time | `TIME_UNVERIFIED` WARN | HUB | Recording uses device date; no silent claim of calibrated UTC | affected session |
| Account | `SURFER_ASSIGNED` INFO | HUB | Signed assignment accepted; actor/owner application UUIDs, no tokens/emails | null/current when relevant |
| Account | `HANDOVER_CONFIRMED` INFO | HUB | Explicit different-owner handover; prior session ended normally | prior session |
| Storage | `QUEUE_HIGH` WARN / `QUEUE_RECOVERED` INFO | STORAGE | Cross configured backlog threshold in either direction | current or null |
| Storage | `STORAGE_WRITE_FAILED` ERROR | STORAGE | Durable operation failed; retained-data and recovery status | affected session |
| Hardware | `PHYSICAL_IO_UNAVAILABLE` WARN | HUB | Configured GPIO driver cannot open/run; interface/safe error only | null/current |
| Logging | `LOGS_DROPPED` WARN | STORAGE | Bounded diagnostic queue discards lower-priority records; aggregate count | null |

Successful start/end messages must follow local database success. Upload recovery
must follow accepted backend receipts, not merely Wi-Fi green. Sensor absence
must never fabricate zero-valued measurements. A new session gets new IDs; pause
and resume preserve IDs. Offline events keep event time and gain server upload
time later. If reliable UTC is unavailable, preserve the device date with explicit
time-quality context; do not silently label it calibrated or infer UTC from the
Android timezone. Same-ID retries must not create duplicate rows.

## Proposed upload, safety and retention policy

- Persist structured Pi events in a separate bounded diagnostic outbox; do not
  compete without bounds with the sensor outbox. Initial proposal: 2,000 records
  or 4 MiB, whichever is reached first; reserve capacity for WARN/ERROR and report
  dropped DEBUG summaries. This queue is not implemented yet.
- Upload INFO transitions and WARN/ERROR, with DEBUG disabled by default or enabled
  for a bounded support session. Batch and rate-limit reconnect/packet warnings;
  summarize repeated failures. Never upload every decoded sensor value as a log.
- Each event carries stable UUID, actual producer/device UUID, optional session
  UUID, UTC occurred_at, stable code, short message and allowlisted context.
  Backend assigns uploaded_at and authorizes producer/session ownership. No
  unauthenticated client logging endpoint or direct Firestore writes.
- Never include passwords, ID/refresh/upload tokens, Wi-Fi secrets, API/private
  keys, full raw packets or arbitrary caller-supplied objects. Current trusted
  helper redacts sensitive context keys and Bearer strings; it is not a universal
  free-text secret detector. Producers must omit secrets before persistence.
- Stack traces only for meaningful errors, sanitized and bounded. Displaying an
  event must not expose its internal ingestion fingerprint.
- Current Firestore logs have no implemented TTL/automatic retention policy.
  Proposed review defaults: DEBUG 30 days, INFO 90 days, WARN/ERROR 180 days, audit 365 days;
  these are proposals, not active deletion rules. Approve retention and sampling
  before implementing cleanup.

## Admin browsing and interpretation

All authenticated admins may read all persisted system_logs, including sessionless
and all-group events; membership is not a log-visibility requirement. Live Logs
means newly **uploaded** persisted rows, including delayed offline events.
Historical Logs reads the same collection by event time or upload time over an
explicit date range. It does not refer to separate historical storage. Filters,
saved severity defaults, selected component/session/producer and the 1,000-row
visible cap can hide otherwise accessible records; use pagination/catch-up and
inspect the chosen time basis. The initial historical range is the previous day.
No rows in a filtered view does not prove that no rows exist.

For this checkpoint, admin session read access is expanded to all surfers/live
and ended sessions, independent of membership/peer sharing. Navigation is group →
surfer → session; surfers without an approved existing group belong under
“Ungrouped.” Multiple group memberships may show the same surfer in multiple
branches; underlying sessions/selections stay keyed by their original UUID.
This read access does not grant owner-only rename/sharing or group-management
permissions. Coaches and surfers retain their existing authorization rules.

Next logging implementation checkpoint, after catalogue review: authenticated
scoped log ingestion, separate Pi durable log outbox, transition instrumentation,
redaction/rate-limit tests and offline recovery. Existing unrecorded events cannot
be recovered retrospectively from the Firestore log table.
