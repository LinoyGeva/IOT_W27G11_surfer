# Firestore database design — current implementation

Reviewed on 2026-12-15, including the online configuration checkpoint. This document
owns the implemented Firestore paths, stored fields, writers and persistence
semantics. It describes the local backend, including its current limitations;
it is not a claim of production deployment or teammate approval of sensor
interpretation. Update it when persistence code changes.

The [controller contract](controller-integration.md) owns recording and upload
behavior. [JSON schemas](dashboard.schema.json) define validated boundary models,
not every private database document. [The backend guide](../cloud/README.md)
owns API usage, emulator commands and deployment instructions.

## Database boundary

```mermaid
flowchart LR
    Sensors[HR and Atlas] -->|Bluetooth| Pi[Android Pi: SQLite outbox]
    Pi -->|Authenticated REST over Wi-Fi| API[Backend: Firebase Admin SDK]
    API --> DB[(Firestore)]
    Browser[Web dashboard] -->|Authenticated REST and SSE| API
```

The Pi and browser never access Firestore directly. All database writes below
come from backend code or explicitly invoked trusted setup/test tools. The
[rules](../cloud/firestore.rules) deny every direct client read/write, including
admin clients. The Admin SDK bypasses these rules, so authorization is enforced
by the backend on requests and live delivery.

The public controller [clock bootstrap](controller-integration.md#application-clock-calibration)
returns infrastructure UTC metadata only. It does not access Firestore or grant
access to application data. Calibration adds no collections or sample fields.

Demo controller routes are mounted with `FUNCTIONS_EMULATOR=true`, project
`demo-aerovision` or `demo-aerovision-test`, and both Auth/Firestore emulator hosts.
Online controller routes are disabled by default and require
`AEROVISION_CONTROLLER_PROJECT` to match the real runtime `GCLOUD_PROJECT`, with
no Functions/Auth/Firestore emulator flags or hosts. This gate does not relax
verified-surfer authorization. The hub can use explicitly configured HTTPS
Firebase Hosting/Google Auth endpoints in debug or release builds; HTTP emulator
uploads remain debug-only. Unconfigured builds do not upload. The direct Wi-Fi
gateway is only a development transport to the Mac's emulators. The
[online deployment guide](../cloud/README.md#online-deployment) owns project,
region and deployment evidence.

## Identity and storage conventions

- Application user IDs, group/session/sample/log IDs and job IDs are UUID strings.
  `auth_identities` maps Firebase Authentication UIDs to application user UUIDs.
  Email, password handling, verification and account disabling belong to Firebase
  Authentication; they are not fields in the `users` documents.
  Accounts, application mappings and memberships are project-scoped; switching
  projects does not migrate emulator identities or relabel their recordings.
- Composite membership IDs, invitation hashes, layout contexts and fixed private
  document names are exceptions to UUID document IDs, listed below.
- Required model fields remain present when nullable; `null` is distinct from
  zero. Samples store `sample_id` and `session_id` in their bodies as well as
  using UUID paths. The current reader expects those fields.
- Stored event times are native Firestore `Timestamp` values. REST uses UTC
  RFC 3339 strings and preserves available timestamp precision. Controller writes
  explicitly truncate storage to microseconds but retain original nanosecond
  positions in retry fingerprints/private state.
- There are no relational foreign keys. Transactions, ownership checks and
  application queries enforce relationships. There is no `session_meta`
  collection and no automatic adapter for a separately managed controller DB.

## Accounts, groups and membership

Source: [accounts.ts](../cloud/src/accounts.ts),
[models.ts](../cloud/src/models.ts), [groups.ts](../cloud/src/groups.ts) and
[provision-admin.ts](../cloud/src/provision-admin.ts).

| Document path | Stored fields | Writer / meaning |
| --- | --- | --- |
| `auth_identities/{firebase_uid}` | `user_id` | Registration or trusted admin provisioning; stable UUID mapping |
| `users/{user_id}` | `user_id`, `display_name`, `user_type` | Registration/profile update/admin script; role is `coach`, `surfer` or `admin` |
| `groups/{group_id}` | `group_id`, `group_name`, `head_coach_user_id` | Group management; one Head Coach UUID |
| `relations/{group_id}_{user_id}` | `group_id`, `user_id`, `user_type`, `membership_status`, `requested_at`, `reviewed_at`, `reviewed_by`, `revision` | Membership management; one document per group/user pair |
| `invitations/{sha256_of_token}` | `group_id`, `created_by`, `expires_at` | Head Coach invitation; raw invitation token is not stored |

Membership `user_type` is `coach` or `surfer`; an admin's group membership uses
`coach`. Status is `pending`, `approved`, `rejected` or `removed`. Review fields
are null for a pending request. Revisions prevent stale membership actions.
Invitation expiry and the issuing Head Coach are checked when used; expired
invitations are not automatically deleted by a configured TTL.

Public registration accepts only coach/surfer profiles. Admin provisioning uses
the trusted script. Verified email is required for group creation and membership
requests, and for every controller write. The backend resolves the current
account and role rather than trusting caller-supplied ownership or admin claims.

## Sessions and sharing

Source: [sharing.ts](../cloud/src/sharing.ts),
[sessions.ts](../cloud/src/sessions.ts) and [controller.ts](../cloud/src/controller.ts).

`sessions/{session_id}` contains the following fields:

| Field | Stored type | Meaning / writer |
| --- | --- | --- |
| `session_id` | UUID string | Immutable session identity, created by the backend |
| `user_id` | UUID string | Immutable owner; must resolve to a surfer |
| `started_at` | Timestamp | Immutable Pi capture start |
| `time_quality` | string | Controller-reported `network_calibrated` or `device_unverified`; `unknown` for legacy producers. Immutable with controller Start; absence on older stored sessions reads as `unknown`. |
| `ended_at` | Timestamp or null | Null when open, including paused capture; immutable once accepted by controller End |
| `last_received_at` | Timestamp or null | Initially null; server commit time when new telemetry is accepted |
| `recording_state` | string | `recording`, `paused`, `ended`, or `unknown`; explicit controller status, never inferred from missing telemetry. Old open sessions without tracking read as `unknown`; ended sessions read as `ended`. |
| `recording_state_changed_at` | Timestamp or null | Pi capture-state change time from the fixed session clock anchor; separate from sensor reception time |
| `recording_state_uploaded_at` | Timestamp or null | Server acceptance time of the latest applied status; late/identical retries do not refresh it |
| `display_name` | string or null | Initially null; owner-only rename patches this field |
| `sharing_revision` | integer | Initially zero; advances on sharing replacement or cleanup |

These metadata fields live in the same session document as the capture interval.
Each backend operation changes its own fields; uploads do not replace owner edits.

| Document path | Stored fields | Meaning |
| --- | --- | --- |
| `sessions/{session_id}/group_access/{group_id}` | `group_id` | Explicit peer-sharing grant; no documents means an empty list |
| `users/{user_id}/default_share_groups/{group_id}` | `group_id` | Owner's current defaults for newly accepted sessions |

On first backend creation, one transaction creates the session, its creation
fingerprint and grants copied from the owner's currently approved default groups.
For an offline recording, these are the defaults at first server acceptance,
not at the offline tap time. The code does not resolve defaults from Firestore
`createTime` or historical default snapshots. Identical Start retries do not
recopy defaults or overwrite later label/sharing edits. Changing defaults does
not itself change existing sessions; a separate confirmed bulk operation can.

An open session stays open through connectivity loss. End cannot precede Start or
an accepted sample. Buffered samples are still accepted after End when their
original `received_at` falls inside the inclusive recording interval. New data
updates `last_received_at`; identical sample retries do not refresh upload health.

Coach session reads require approved common-group access to the surfer.
Admins may read all existing surfers and their open/ended sessions, including
ungrouped surfers, independently of membership and peer-sharing grants. This
read scope is checked again for every live delivery and does not grant owner-only
rename/sharing or group-management permissions. Surfers can read their own
ended history, or another surfer's ended history through an explicit grant and
current common approved membership. Surfers cannot use the live telemetry API.
Owner rename/sharing operations can also apply to open sessions. Sharing grants
control peer history, not a coach's group-based access.

## Measurement documents

Source: [dashboard.schema.json](dashboard.schema.json),
[controller.ts](../cloud/src/controller.ts) and [metric registry](metrics.json).
Every listed field is required by the current sample schema, including nulls.
The common fields are `sample_id` (UUID), `session_id` (UUID), and `received_at`
(native Timestamp after ingestion). `received_at` is Pi reception time, not cloud
arrival time. Samples have no `uploaded_at` field; server acceptance is recorded
on batch receipts and the session's `last_received_at`.

| Document path | Additional stored fields and types |
| --- | --- |
| `sessions/{session_id}/atlas_samples/{sample_id}` | `sog_mps`, `heel_raw_deg`, `trim_raw_deg`, `heading_deg`: number or null; `cog_deg`: integer or null; `latitude`: number in −90…90 or null; `longitude`: number in −180…180 or null |
| `sessions/{session_id}/heart_rate_samples/{sample_id}` | `bpm`: integer; `contact_detected`: boolean or null; `energy_expended_kj`: integer or null; `rr_intervals_ms`: ordered array of numbers |
| `sessions/{session_id}/motion_samples/{sample_id}` | `acc`, `gyro`, `mag`: vector or null; `source_timestamp_ns`: decimal integer string or null; `source_clock`: string or null |

A vector contains numeric `x`, `y` and `z`. Source-clock nanoseconds are separate
from UTC reception time. Storage units and source-field mappings are owned by
the metric registry; HUD/web display conversion does not rewrite stored values.
Raw heel/trim signs remain unchanged.

### Current validation and reader limits

- Controller ingestion validates schemas, matching path/body session IDs,
  unique sample IDs within a batch, immutable content and capture bounds.
- The schema does **not** currently enforce nonnegative speed/BPM/energy,
  positive RR intervals, heading/COG physical ranges, or at least one non-null
  motion vector. These are gaps relative to stricter proposal documents, not
  guarantees made by the implementation.
- [telemetry.ts](../cloud/src/telemetry.ts) selects one newest document per
  stream by `(received_at DESC, sample_id DESC)`. An Atlas null does not fall
  back to an earlier number. Motion also uses one newest whole event: a null
  vector does not retain an older observation with an independent clock.
- Raw ranges are inclusive and ordered by `(received_at ASC, sample_id ASC)`;
  cursors continue strictly after that pair. Ordering uses the stored ID field,
  not Firestore document metadata. Path-only IDs are not supported by this reader.
- `streamPolicy` currently assigns all three streams `fresh_ms: 5000`,
  `stale_ms: 15000`, and `future_tolerance_ms: 5000`. Age through 5 seconds is
  fresh, through 15 seconds delayed, and older data stale. More than 5 seconds
  into the future is a timing issue; future observations within that tolerance
  currently appear fresh with displayed age zero. Live latest responses retain
  stale numeric values alongside stream status; historical snapshots suppress
  stale metric values. These thresholds still need physical calibration.
  Age comparisons use `Timestamp.toMillis()`, independently of full-precision
  timestamp/ID ordering for pagination.
- Latest metrics check finite numbers and future timing; there is no comprehensive
  adapter validating arbitrary external Firestore documents against older
  proposal contracts.
- The Pi currently records live HR/Atlas. Motion schema, ingestion and synthetic
  tests exist, but live motion acquisition is not connected.

## Settings and private layouts

Source: [settings.ts](../cloud/src/settings.ts),
[preferences.json](preferences.json) and [layouts.json](layouts.json).

| Document path | Stored fields |
| --- | --- |
| `user_settings/{user_id}` | `user_id`, `theme`, `speed_unit`, `timezone`, `data_preferences`, `revision`, `updated_at` |
| `users/{user_id}/layouts/{context}` | `layout_id`, `user_id`, `screen_context`, `document`, `revision`, `updated_at` |

`data_preferences` contains `schema_version`, `default_metrics`,
`precision_by_metric`, `recent_window_minutes`, and admin-only `log_display`.
The catalogs own nested defaults and layout widget definitions; contexts and
allowed widgets are role-filtered. A layout's `document` is the saved layout JSON.

Settings GET and sharing-defaults GET create missing settings at revision zero.
Settings edits and default-group changes compare/increment the same settings
revision. Layout GET returns computed defaults without creating a layout document;
save/reset writes a document, keeps its existing `layout_id` if present and
increments revision. An explicitly saved empty layout remains empty. These
preferences/layouts never grant session access. Their `updated_at` values use
the backend clock (`Timestamp.now()`), not a server commit sentinel.

## Logs

Source: [accounts.ts](../cloud/src/accounts.ts), [logs.ts](../cloud/src/logs.ts)
and [log registry](logs.json).

`system_logs/{log_id}` contains `log_id`, nullable `session_id`, `occurred_at`,
`uploaded_at`, `producer_id`, `component`, `level`, `event_code`, `message`,
`context`, and nullable `stack_trace`. Both time fields are native Timestamps:
event time versus first server acceptance time. Application audit writes use
producer `dashboard-api`, level `INFO`, component `OTHER` and record the original
component/actor in context. Persisted cloud logs are readable only by admins. The planned [user-safe BLE diagnostics](logging.md#required-offline-bluetooth-diagnostics) are a separate scoped projection for the phone setting up the Pi, not access to this collection.

The internal trusted `acceptLog` helper validates/sanitizes input, normalizes
unknown levels/components to `UNKNOWN`/`OTHER` while retaining their original
text in context, and adds private `_ingest_fingerprint`. That field is absent
from ordinary application audits and excluded from public log responses.
Identical helper retries keep the original upload time; conflicting content under
an existing ID returns 409. There is no controller log-upload route or Pi log
synchronization yet. A log may have `session_id: null`. The [logging catalogue](logging.md) distinguishes current writers, local-only diagnostics and proposed controller events.

## Private receipts and workflow documents

These are backend persistence details, not public client models. They must remain
with the data they protect; there is no implemented pruning/retention or TTL policy.

| Document path | Stored fields / purpose |
| --- | --- |
| `session_creations/{session_id}` | `fingerprint`: immutable internal creation identity |
| `sessions/{session_id}/controller_state/recording` | `start_position`, `start_fingerprint`, `latest_position`, `state_sequence`, `state_position`, `end_position`, `end_fingerprint`, `end_reason`, `start_ack`, `end_ack` |
| `sessions/{session_id}/controller_states/{state_sequence}` | Private immutable `fingerprint` and status `ack` (`contract_version`, `session_id`, `operation: state`, `state_sequence`, `state`, `accepted_at`); retries recheck ownership/device scope. No direct client reads/writes. |
| `controller_samples/{sample_id}` | `session_id`, `stream`, `fingerprint`: global immutable sample identity across sessions/streams |
| `controller_batches/{batch_id}` | `fingerprint`, `ack`: immutable batch contents and original acknowledgment |
| `membership_cleanup/{group_id}_{user_id}` | `job_id`, `status`: current cleanup lock (`pending`/`done`) |
| `cleanup_jobs/{job_id}` | `user_id`, `group_id`, `status`, `after`: recoverable membership cleanup cursor |
| `sharing_jobs/{job_id}` | `job_id`, `user_id`, `group_ids`, `groups`, `targets`, `memberships`, `preview_token`, `session_count`, `processed`, `updated`, `skipped`, `status`, `message`, `created_at`, `updated_at` |
| `sharing_bulk/{user_id}` | `job_id`: current/last bulk-sharing job |
| `users/{user_id}/sharing_requests/{request_uuid}` | `job_id`, `fingerprint`: owner-scoped bulk-request idempotency receipt |

Controller positions are `[seconds, nanoseconds]`, retaining original timestamp
precision. `latest_position` and `end_position` begin null; `start_position` is
set at creation. Fingerprints are strings; the end fingerprint/reason/ack begin
null. An accepted end reason is `user_stop`, `process_interrupted` or
`storage_error`. Start/end acknowledgments
contain `contract_version`, `session_id`, `operation` and server `accepted_at`.
Batch `ack` contains `contract_version`, `batch_id`, `session_id`, `stream`,
server `accepted_at`, `accepted_ids` and `existing_ids`. Same-batch retries return
the same receipt. A new batch containing only existing samples can receive a new
batch receipt without advancing session freshness.

Controller upload routes require their private recording state. They reject
adopting a preexisting fixture/external session without that state, rather than
silently attaching a controller or replacing its contents.

Bulk `targets` contain `{session_id, revision}`, `memberships` maps selected
group IDs to membership revisions, and `groups` snapshots their IDs/names.
Status is `pending`, `running`, `completed` or `blocked`; `message` starts null.
Newer owner edits are skipped rather than overwritten. Job creation/update times
use the backend clock. Sources: [sharing.ts](../cloud/src/sharing.ts),
[cleanup.ts](../cloud/src/cleanup.ts), [groups.ts](../cloud/src/groups.ts) and
the creation triggers in [index.ts](../cloud/src/index.ts).

`membershipSharingCleanup` handles new `cleanup_jobs` documents;
`sessionSharingBulk` handles new pending `sharing_jobs` documents. There is no
session-creation trigger: initial grants commit inside the Start transaction.

Membership removal revokes reads immediately. Cleanup deletes old grants/defaults
in bounded transactions; reapproval is blocked while the current cleanup is
pending. Cleanup status is `pending` or `done`; `after` is null initially and then
the last processed session UUID. Bulk sharing uses recoverable progress and
owner-scoped request receipts.

## Indexes, operations and evidence

[firestore.indexes.json](../cloud/firestore.indexes.json) is the exact index
configuration: membership/session filters, ascending/descending sample paging,
job listing and log ordering. It also disables indexes for private controller
state/receipts and selected large log/job fields. Do not infer deployment to an
online project from this checked-in configuration.

Firestore Emulator data and exports are separate from online Firebase. The
[backend run guide](../cloud/README.md#run-locally) describes the emulator process;
the [hub verification](../raspberry_pi_hub/README.md#verification) owns hardware
evidence, direct Wi-Fi operation, snapshot locations and unverified failure cases.
Pi SQLite is a separate local journal/outbox, described in the controller contract.
Synthetic fixtures and real measurements must remain distinguishable in evidence.

Older proposals that specify controller-owned direct Firestore writes,
`session_meta`, path-only IDs, `createTime` default-sharing resolution or
independent motion-vector lookup do not describe this implementation. Production
device pairing policy, physical sensor interpretation, controller log uploads and
the validation/reader gaps above remain separate work; this documentation update
does not implement them.

## Device account assignment (2026-12-27)

See [account contract](controller-accounts.md) for authorization and signatures. Backend-private collections, globally denied to direct clients:

| Path | Fields |
| --- | --- |
| `controller_devices/{deviceUUID}` | `device_id`, pinned `public_key` (base64url SPKI), `revoked`, `active_grant_id`, `pending_grant_id`, `created_at`, monotonic `setup_sequence` |
| `controller_grants/{grantUUID}` | Signed claims except `upload_token`, plus `issuer_uid`, `state` (pending/active/retired/superseded), `token_hash`, `cutoff`, `revoked`, `created_at`, optional `accepted_at` |
| `controller_grants/{grantUUID}/session_slots/{sequence}` | Immutable `session_id`; positive decimal sequence document ID |
| `controller_handoffs/{deviceUUID}_{nonceUUID}` | Requester `uid`, `fingerprint`, cached `claims` excluding upload token, `created_at` |

`controller_state/recording` additionally stores optional `device_grant_id` and `device_session_sequence`. The composite handoff ID, decimal slot ID and per-session status sequence ID are intentional exceptions to UUID document naming. Grant secrets are reconstructed server-side from the signing key; only their hashes are stored. Assignment uses existing relationship queries, a single-field `auth_identities.user_id` lookup and direct document reads: no new composite index. Existing global deny rules cover all new paths.
