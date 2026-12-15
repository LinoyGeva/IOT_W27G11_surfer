# Cloud service

The backend implements accounts, groups, Settings, session browsing, telemetry, private layouts and admin logs using **Firebase Authentication**, **Cloud
Firestore**, **Firebase Hosting**, and a **TypeScript/Node.js 22 backend on Cloud
Functions Gen 2**. Application data passes through authenticated REST operations;
direct client Firestore access is denied by [rules](firestore.rules), including
for admin accounts. The Flutter client is in [flutter_app](../flutter_app/README.md).

Development defaults to Firebase Emulators. A Web app has been registered for
the real project through the `aerovision` alias in [.firebaserc](../.firebaserc).
This repository has not deployed its backend or Hosting site. Deployment requires Blaze billing and a
separate review; see [Firebase runtime guidance](https://firebase.google.com/docs/functions/manage-functions).

## Run locally

Use Node.js 22, Java 21 or newer, and Flutter. Build the client first:

```sh
cd flutter_app
flutter pub get
flutter build web --release
cd ../cloud
npm ci
npm run emulators
```

Open **http://127.0.0.1:5050**. The Emulator UI is at
**http://127.0.0.1:4000**; Authentication is on 9099, Firestore on 8280 and
Functions on 5001. Hosting uses 5050 to avoid the Mac service on port 5000.
Firestore uses 8280 (websocket 9350) to leave the earlier emulator on 8080 untouched.
The default project is `demo-aerovision`; emulators do not need service credentials
or a Firebase login. Verification and reset emails appear as local emulator
action links rather than being sent to a real inbox.

Create a coach or surfer, verify their email using the action link, then choose
**I have verified**. A coach can create a group, copy an invitation and approve
requests. Invitations expire after 24 hours and stop working after Head Coach
transfer. A pending request never grants access. Profile updates permit only the
display name; the signed-in user can see their own email and account role.

Local emulator data is in memory and is lost when the interactive emulators stop.
Rebuilding the client requires refreshing the browser; backend changes require
`npm run build`. The Functions emulator reloads the compiled backend.

### Hardware review identity

With the preserved Phase 7 review fixtures imported into the running local
emulators, run from `cloud/`:

```sh
GCLOUD_PROJECT=demo-aerovision \
FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 \
FIRESTORE_EMULATOR_HOST=127.0.0.1:8280 \
node scripts/seed-hardware-review.cjs
```

This guarded helper creates a dedicated verified surfer and review group shared
with the existing fixture coach/admin. It generates **no telemetry**. A random
password is saved only in ignored `local_data/controller-review-account.json`
with owner-only file permissions. Reruns preserve credentials and existing
sharing; conflicting identities or missing credentials stop setup. A test
account does not make physical measurements synthetic: keep measurement source
and evidence explicit. Current hardware results and limitations belong to the
[hub guide](../raspberry_pi_hub/README.md#verification).

### Direct Wi-Fi to local emulators

The Pi can upload directly over Wi-Fi without ADB forwarding or an active ADB
connection. Keep the emulators on loopback as configured. In another terminal,
from `cloud/`, replace both addresses with the devices' current Wi-Fi IPv4s:

```sh
npm run controller:wifi -- MAC_WIFI_IPV4 PI_WIFI_IPV4
```

The development gateway binds ports 5001 and 9099 only on the Mac's specified
network interface and accepts only the specified Pi's source IP. It forwards
demo controller start/end/sample requests, verified-account lookup, password
sign-in and token refresh to the loopback emulators. Firestore, account creation
and emulator administration stay inaccessible through this gateway. Request
bodies and credentials are not logged. Test these boundaries with
`npm run test:controller-wifi`.

Build/install the debug hub with `-PcontrollerHost=MAC_WIFI_IPV4`, then sign in
again: credentials are scoped to the endpoint. No ADB port forwarding is needed;
ADB may be disconnected after installation. Restart the gateway/rebuild the
debug app if the relevant IP addresses change. The two devices need a network
that permits direct communication; Wi-Fi client isolation can block this path.

This local emulator setup still needs the Mac as its server. The intended
production connection is Pi → Wi-Fi/internet → authenticated HTTPS Cloud
Functions, independent of the Mac and ADB. Production device authentication,
HTTPS configuration and deployment remain a separate review; release uploads
are still disabled. Current physical evidence belongs to the
[hub verification](../raspberry_pi_hub/README.md#verification).

## Real-project build

The public Web SDK configuration has been saved as Flutter defines in
`local_data/firebase/aerovision.web.json`, which is ignored by Git. It contains
public client settings, never service-account credentials or CLI login tokens.
From `cloud/`:

```sh
npm run build:firebase -- ../local_data/firebase/aerovision.web.json
```

This verifies the configuration, builds to
`flutter_app/build/firebase/<project_id>/`, and generates the ignored root file
`.firebase-deploy.generated.json` from the canonical Firebase configuration.
That generated configuration serves the real-project bundle. The normal
`flutter_app/build/web/` emulator preview stays separate. Rebuild after changing
the source or canonical Firebase configuration; the helper does not deploy.

After deployment review, with Email/Password Authentication enabled, the default
Firestore database available and Blaze billing configured, deployment uses this
command from the repository root:

```sh
firebase deploy --project aerovision --config .firebase-deploy.generated.json --only firestore,functions,hosting
```

This publishes the app/backend and applies the repository's deny-all direct-client
rules to the project database. Review the effect on any existing clients with the
controller teammate first. Production Pi upload routes remain disconnected. A successful
release build proves compilation, not deployed authentication, IAM or database
access.

## REST and live transport

All routes below use `/api/v1` and require a Firebase ID token in
`Authorization: Bearer ...`. Firebase Authentication handles account creation,
sign-in, email verification, password reset and sign-out; `/registration` creates
the application profile afterward. Registration retries reuse the UUID and do
not change a saved role. A missing profile returns `PROFILE_REQUIRED` so the
client can recover an interrupted registration.

| Route | Behavior |
| --- | --- |
| `POST /registration` | Coach/surfer application profile only |
| `GET /me`, `PATCH /me` | Own identity/profile; update display name only |
| `GET /groups`, `POST /groups` | Own memberships; create group as a verified coach/admin |
| `POST /groups/join-preview` | Limited preview using an invitation token |
| `POST /groups/{id}/requests` | Verified email, invitation token and explicit consent |
| `DELETE /groups/{id}/requests/me` | Withdraw pending request using its revision |
| `GET /groups/{id}/members` | Approved member list for approved members |
| `GET /groups/{id}/requests` | Pending requests for that group's Head Coach |
| `PATCH /groups/{id}/members/{user}` | Head Coach approve/reject/remove using expected revision |
| `POST /groups/{id}/invite` | Head Coach issues an invitation; token stored only as a hash |
| `POST /groups/{id}/leave` | Leave using expected revision; Head Coach must transfer first |
| `PATCH /groups/{id}` | Head Coach renames the group |
| `POST /groups/{id}/head-coach-transfer` | Atomically assign another approved coach |
| `GET /groups/events` | Authorized SSE invalidations, with reconnect/reconciliation |
| `GET /surfers`, `GET /sessions` | Authorized, group-aware surfer/session lists |
| `GET /sessions/{id}` | Authorized session metadata, owner, matching groups and capability hints |
| `PATCH /sessions/{id}` | Owner-only optional session name; null restores the default title |
| `GET /sessions/{id}/latest` | Authorized coach/admin snapshot for one open session |
| `GET /sessions/{id}/samples` | Authorized raw stream pages with inclusive UTC bounds |
| `GET /sessions/{id}/series` | Bounded metric envelopes with extrema and gap markers |
| `GET /live/snapshot` | All-or-nothing authorization for up to four surfers |
| `GET /live/events` | Header-authenticated, permission-checked live invalidations |
| `GET /history/manifest` | Whole-selection authorization, registry and recording data versions |
| `GET /history/snapshot` | Authorized ended-session values at one shared UTC cursor and common range |
| `GET /history/step` | Previous/next sample instant for the focused selected surfer |
| `GET /history/events` | Permission-checked history invalidations for buffered uploads and reconnect |
| `GET /settings`, `PATCH /settings` | Own preferences; revision-checked display changes |
| `GET /sharing-defaults`, `PUT /sharing-defaults` | Surfer-only approved-group defaults; same settings revision |
| `GET /sharing/sessions` | Owner-only paginated sharing management, including open recordings |
| `GET /sessions/{id}/sharing`, `PUT /sessions/{id}/sharing` | Owner access list with revision checks |
| `POST /sharing-defaults/apply-existing/preview` | Validate groups and preview the exact completed-session set |
| `POST /sharing-defaults/apply-existing` | Confirmed idempotent bulk job submission |
| `GET /sharing-jobs`, `GET /sharing-jobs/{id}` | Own recent job results and recoverable progress |
| `GET /layouts`, `GET /layouts/{context}` | Own permitted contexts, saved documents, defaults and widget catalog |
| `PUT /layouts/{context}` | Whole-document, revision-checked private layout save |
| `POST /layouts/{context}/reset` | Revision-checked reset to defaults; revision is never reused |
| `GET /logs/options` | Admin-only proposed level/component registry and bounded-view limits |
| `GET /logs` | Admin-only live, catch-up or historical pages with filters |
| `GET /logs/{id}` | Admin-only details, including logs without a session |
| `GET /logs/events` | Header-authenticated admin invalidations with current-role checks |
| `PUT /controller/sessions/{id}` | Demo emulators only: verified surfer starts its own immutable session |
| `PUT /controller/sessions/{id}/end` | Demo emulators only: owner closes capture; buffered uploads remain valid |
| `POST /controller/sessions/{id}/samples` | Demo emulators only: atomic stream batch with durable acknowledgment |

Browser lists return `items` and `next_cursor`; default page size is 50, maximum
100. Raw telemetry has its own page limits, described below.
Own group lists include approved memberships and pending requests only.
The client follows every page. Inputs are validated against the canonical
[shared schema](../contracts/dashboard.schema.json), copied into the deployable
Functions bundle during build. Identity always comes from the verified token.
Administrative SDK access does not replace application authorization. Admins
still need approved common coach membership to read a surfer's session metadata.
Surfers can read their own ended metadata and currently shared ended sessions.
Owner-only sharing writes and confirmed bulk operations are described below.

Group SSE uses header authentication, never URL tokens. Each initial connection
and five-second pulse asks the client to reconcile authoritative paginated REST
state. Thus missed invalidations do not lose membership state. Every delivery
rechecks the account and application identity. Streams rotate after 45 seconds;
the client reconnects with backoff and refreshes state. This fits the
[Hosting 60-second request limit](https://firebase.google.com/docs/hosting/functions).
Event IDs are invalidation identifiers, not a durable telemetry history cursor.
Telemetry and log recovery are described below. The manual Refresh action also works when live transport is unavailable.

## Authorization and consistency

Group creation, approved creator membership and Head Coach assignment commit in
one transaction. Review actions compare `expected_revision`; rejected/withdrawn
requests can be resubmitted but do not automatically become approved. Transfer
and removal transactions read the same group and target membership so concurrent
operations cannot remove the current Head Coach. Membership decisions and sharing
cleanup write server-side audit logs without credentials or tokens.

Removal/leave immediately revokes that membership's access. A recoverable
`cleanup_jobs` trigger clears default sharing and per-session access in bounded
transactions, advancing affected revisions. Approval after rejoining is blocked
until cleanup finishes, preventing old sharing from reappearing. Failed worker
delivery retries from its committed cursor. Sharing writers also
validate current membership transactionally. Other approved common groups can
continue to grant access.

The [Firestore indexes](firestore.indexes.json) support the implemented membership
lists, common-group checks and cleanup queries. Emulator tests do not establish
production index readiness, billing, deployed IAM or physical-device behavior.

## Session browsing

Live lists contain open recordings; History contains ended sessions. Use
`mode=live|history`, with `scope=authorized` for coach/admin accounts or
`scope=own|shared` for surfer history. Optional `group_id`, `surfer_id`, `from`
and `to` narrow access; date bounds are inclusive and filter session **start**
time. Use full RFC 3339 timestamps with offsets. `recent=true` applies to Live
and checks recent server-accepted uploads, independently of sensor freshness.
No connectivity state closes a recording.

Lists deduplicate identities across approved groups. Session pages sort by
`started_at` descending then `session_id` descending, preserving Firestore time
precision in cursors. They bound scanned candidates, so an empty page may still
have `next_cursor`; follow it to continue. Cursors are tied to the viewer and
filters, never grant access, and must be discarded when filters change. Every
page/read recomputes membership and sharing permissions transactionally.
The sessions index is maintained in [firestore.indexes.json](firestore.indexes.json).

Metadata uses the shared `SessionMetadata` response: `session`, `owner`,
`matching_groups`, `capabilities` and `upload_health`. Own history survives leaving
all groups. Peer history requires an explicit group-access entry and both surfers'
current approved memberships. Admins retain the coach membership boundary.
Names accept 1–80 trimmed characters or null; only the owner can change them.
Renaming does not change session measurements, timestamps or sharing revision.

The client retains up to four selected surfers, one session per surfer, across
filters. Membership SSE invalidations trigger fresh lists and direct checks of
selected/detail sessions, including selections outside the current filter.
Another valid group grant preserves the selection; revoked access clears it.
Session details and copied URLs use the same authorized metadata endpoint.
Live telemetry and historical playback are implemented below.

### Synthetic review data

With the interactive emulators running, from `cloud/`:

```sh
GCLOUD_PROJECT=demo-aerovision FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 FIRESTORE_EMULATOR_HOST=127.0.0.1:8280 npm run seed:demo
```

The script refuses any other project/hosts. It creates two synthetic groups,
four surfers, a coach, a trusted-script-provisioned administrator, open/ended
session metadata and explicit peer grants.
It creates no measurements. Re-running preserves existing records, names and
sharing edits; these fixtures are local and disappear when the emulators stop.

Review at **http://127.0.0.1:5050/?screen=history**:

| Account | Review purpose |
| --- | --- |
| `coach@example.test` | Group/surfer filters and deduplicated cross-group sessions |
| `noa@example.test` | Own/private history and owner-only naming |
| `amir@example.test` | Own history and explicitly shared North sessions |
| `dana@example.test` | Own history and South-group isolation |
| `eli@example.test` | Fourth surfer for multi-surfer Live review |
| `admin@example.test` | Admin log layouts and the same group-scoped live surfers |

All use the **local-only** password `Synthetic-review-123!`. These are disposable
synthetic accounts, not production credentials. These fixtures generate no real
sensor feed. The separate physical Pi preview and its measurement provenance
are recorded in the [hub verification](../raspberry_pi_hub/README.md#verification).

## Live telemetry

`GET /live/snapshot?session_ids=UUID,UUID` authorizes the entire selection before
reading measurements. It accepts 1–4 unique sessions with one surfer per session;
coach/admin membership rules apply. Surfers cannot use live snapshots or events.
Each item contains session metadata and independent latest-stream values; an
ended session has `latest: null`, allowing other selected surfers to continue.
The single-session `latest` endpoint instead returns `409 SESSION_ENDED`.

Every stream uses the latest `(received_at, sample_id)` record, never a search for
a previous non-null field. A new null is missing; zero stays numeric. Invalid
numbers become unavailable and future-dated observations show a timing issue.
Freshness is independent of recording state, upload health and app connectivity.
Server-supplied per-stream defaults are fresh through 5 seconds, delayed through
15 seconds, stale thereafter, with a 5-second future tolerance. These still need
calibration against the confirmed controller sampling rates.

Raw samples require `stream=atlas|heart_rate|motion`, `from`, `to` and optionally
`limit`/`cursor`. Bounds are inclusive, range length is at most 24 hours, default
page size is 500 and maximum 2000. Cursors bind session, stream and exact bounds;
they resume after the full native timestamp and sample UUID. Stored timestamp
precision is retained in JSON. Coaches/admins can read authorized open/ended data;
surfers can read only authorized ended data. Every page checks permission again.

Series require `metric`, `from`, `to` and optionally `max_points` (24–1200,
default 1200). At most 300 buckets retain first/last and min/max sample references,
explicit null markers, and source-gap markers. Values remain in storage units.
Empty buckets break chart lines; buckets containing gaps show extrema without
connecting through missing data. The client converts speed and labels heel/trim
charts as raw degrees; metric cards wrap angles for display. No interpolation,
analytical summaries, map or pose reconstruction is included. Series scan in
1000-record pages with a 20,000-record cap per request. A denser range returns
`422 RANGE_TOO_DENSE`; the affected chart offers retry/a shorter window while
latest metrics and other charts remain available. Actual controller workloads
and production latency/cost remain unmeasured.

Live SSE rechecks the Auth account and **every selected session** before its
initial and two-second invalidations, including while the client is frozen.
It emits `sync_required`, `session_ended` or `access_revoked`, with no cached
measurement payload. Streams rotate after 45 seconds. The shared header-auth
client reconnects with bounded backoff, detects silent streams, cancels on close
and never places tokens in URLs. Group events use the same client transport.

Initial load, reconnect and subsequent invalidations replace the complete visible
chart window after a fresh snapshot; five-second polling also recovers state if
SSE is unavailable. Re-reading the bounded window captures late uploads without
letting them replace a newer latest record. Charts do not append duplicate fetches.
A partial/private multi-session request fails without a partial measurement result.
Revocation clears both current and frozen caches, then retains only sessions that
still pass direct authorization checks. Leaving the screen closes its subscription,
cancels timers and generation-tags outstanding requests.

### Synthetic telemetry review

After `seed:demo`, from `cloud/`, with the same local emulator environment:

```sh
GCLOUD_PROJECT=demo-aerovision FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 FIRESTORE_EMULATOR_HOST=127.0.0.1:8280 npm run seed:live -- --seconds 900
```

This explicit producer refuses other projects/hosts and non-synthetic/ended
fixtures. It seeds five minutes of synthetic readings, then produces one batch
per second for the requested duration (0–3600 seconds). Omit `--seconds` to seed
only. It uses stable sample UUIDs, includes zero/missing board readings and
independent missing motion vectors, and leaves Amir's heart-rate stream absent.
It is a local fixture producer, not the Pi ingestion implementation or a website
simulator. Stopping it leaves recordings open while stream ages become stale.

Open **http://127.0.0.1:5050/?screen=live**, sign in as the synthetic coach, select
up to four surfers and choose **Open view**. Review Compare/Split, focus, units,
Freeze/Back to live, the saved chart window and independent stream status. Nothing
in this workflow connects real uploads or deploys to the Firebase project.

## Historical playback

History opens with a full-range graph for each registered variable and one shared
UTC cursor. The client first calls `GET /history/manifest?session_ids=UUID,UUID`.
This lightweight transaction authorizes all 1–4 ended recordings, enforces one
session per surfer and positive full-date common overlap, and returns metadata,
metric definitions, stream age policies and an opaque data version per recording.
Coaches/admins need approved common coach membership; surfers need ownership or
current sharing. Open surfer recordings remain hidden by the metadata rule.

Each selected recording then loads in batches through the existing authorized
`GET /sessions/{id}/samples` API. All three streams are paged independently, with
up to 2,000 samples per page. Recordings longer than 24 hours use adjacent time
chunks; inclusive boundaries and retry IDs are deduplicated by `sample_id`.
The full recording, including data outside the multi-surfer common range, is kept
only in memory for the current view. Nothing is written to browser storage.
Every page rechecks access. A newer batch or view closure discards older responses;
new recordings are published together only after the complete selected set loads.

The browser bounds a load to 250,000 sample reads, 64 MiB of encoded sample data
and 1,000 page requests across the selection. Exceeding a limit shows an explicit
error without displaying partial recordings. Selecting fewer sessions can reduce
the load. Larger single recordings will need a separate chunk/export design;
these checks are not evidence of sustained production performance.

Playback, timeline seeking, graph tap/horizontal drag, ten-second jumps and sample
stepping operate entirely on loaded data. A shared monotonic clock schedules local
updates every 33 ms; no REST measurement request is made for a playback tick or
seek. Values use binary search for the latest original stream sample at or before
the cursor. Equal timestamps choose the largest sample ID, null stops carry-forward,
zero stays numeric, and readings older than `stale_ms` become unavailable. Motion
source timestamps remain decimal strings. No numeric interpolation is performed.

`common_start` is the latest full start and `common_end` the earliest full end
across every selection. Bounds are inclusive, but a zero-duration meeting point
is rejected. Selection changes preserve the cursor while it stays in the overlap,
otherwise clamp it. Removing a session within the view reuses remaining loaded
recordings; removing the last returns to the picker. Atlas is preferred for sample
steps, then HR, then motion if unavailable in the active range. Steps move between
distinct instants and never switch streams merely to cross a gap.

Graphs span the whole session for one surfer, or the full common overlap for
multiple surfers. Each variable gets its own stable-scale chart with a shared
cursor, stable surfer colors and a bounded 300-bucket min/max/first/last envelope.
Nulls and time gaps break the line. Future recorded chart points may be visible;
numeric widgets never use them. Graphs are cached for the loaded data and range.
The **Dashboard** view retains the private layout editor; historical chart widgets
also show the full range, while Live keeps its saved 1/5/15-minute windows. The Map
remains an empty block. Status/progress/messages occupy fixed space so updates do
not push plots or change scroll position; complete messages and retry are available
from the status controls.

`GET /history/events?session_ids=...` authenticates every connection and every
2-second invalidation. Invalidations and 5-second polling request the manifest;
unchanged data versions do not download samples again. Changed recordings reload
in the background without interrupting the current cursor. Versions depend on the
session start/end and agreed server-acceptance `last_received_at`: accepting buffered
samples must update that timestamp with the stored data. Production controller uploads
remain disconnected pending contract confirmation. **Refresh records** forces a
complete reload, including synthetic writes that do not advance acceptance metadata.
Revocation clears loaded samples, charts and details. Hiding/closing stops playback
and subscriptions and clears raw data. Existing indexes and deny-all client rules
cover these queries; no new Firestore index or direct client access is needed.

The canonical schema includes `HistoryManifest`, using the shared stream policy
and metadata models. `GET /history/snapshot` and `/history/step` remain authorized
server equivalents for diagnostics and existing callers; the current viewer uses
local snapshots and steps. No controller payload or stored sample format changes.

### Synthetic playback review

After `seed:demo`, from `cloud/` with the interactive emulators running:

```sh
GCLOUD_PROJECT=demo-aerovision FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 FIRESTORE_EMULATOR_HOST=127.0.0.1:8280 npm run seed:history
```

This command refuses other projects/hosts and writes only deterministic samples
under the four reserved synthetic ended recordings. IDs survive retries; existing
samples, session names and sharing edits are preserved. It supplies Atlas, HR and
raw motion, an initial zero, a null at +80 seconds and a 50-second sample gap.
On the existing review fixtures it creates 4,284 samples; a second run preserves
them all without duplication. No timer or real controller upload is started.

At **http://127.0.0.1:5050/?screen=history**, sign in with a
[synthetic review account](#synthetic-review-data). Select the Noa, Amir and Dana
morning recordings as the coach, then **Open view**. Try seek, ten-second jumps,
sample steps, rate changes, a segment with Loop, and Edit screen. Noa can review
her private recording and use Shared with me for permitted peers. API checks
through local Hosting verified overlap, zero/null/gap readings, sample stepping,
charts and surfer isolation. Batched API review also checks all streams/pages
against the manifest: 3,213 unique samples across 18 pages from the three morning
recordings, three streams and 15 variables. Flutter tests exercise local playback, graph gestures,
fixed plot/scroll geometry, loading bounds and narrow/wide rendering; browser gestures, full screen and browser-native warnings still need
manual review. Nothing in this phase deploys or connects Pi ingestion.

## Settings persistence

`GET /settings` creates missing settings once, with an optional `timezone` query
for the browser's initial timezone. Later reads never replace a saved timezone.
Defaults and role-specific options come from the shared preference/metric
catalogs. Saves validate the complete submitted fields, compare the revision
transactionally and increment it only after a successful write. Unknown metrics,
out-of-range precision, invalid timezones, arbitrary fields and unauthorized log
preferences are rejected. No settings/layout write grants telemetry access.

Sharing-default writes validate current approved memberships transactionally,
replace only the default list and advance `user_settings.revision` and
`updated_at` together. Membership cleanup uses the same settings document so
concurrent writers cannot restore removed access. Existing sessions are untouched
by these preference writes. The internal creation service and explicit session/bulk
operations are described below; production controller uploads remain disconnected.

## Session sharing

Phase 7 keeps coach authorization independent of peer sharing. Only a surfer can
read or replace their own `group_access` list; coaches, admins and peers cannot
manage it. A save replaces the entire UUID list, including an empty list, using
`expected_revision`. It validates current approved surfer memberships and pending
cleanup locks in the same transaction, advances `sharing_revision` and writes an
audit record. A stale revision returns `409 SHARING_CONFLICT` without changing the
saved list. Shared history still requires an ended session and a currently
approved common group for both owner and viewer. It never grants surfer Live access.

The owner-only `/sharing/sessions` list includes open and ended session metadata,
ordered by UUID with the existing bounded page/cursor convention. It permits
configuration of sharing before a recording ends without exposing any open-session
measurements. Other metadata/telemetry endpoints retain their existing privacy
checks. The client offers **Group sharing** on owned History details, plus
**Settings → Group sharing → Manage session sharing** for open/ended recordings.
Its isolated draft supports Save, confirmed discard, and conflict Reload saved
version or an explicit reviewed retry. Defaults remain independent of each list.

### Internal new-session initialization

The trusted integration function
[`createSessionWithSharing`](src/sharing.ts) accepts `SessionCreate`: application
`session_id`, surfer `user_id` and full UTC/offset `started_at`. It is deliberately
not exposed as a public REST endpoint. The future uploader must resolve trusted
controller identity/application UUID mapping before invoking it. No real Pi upload
is connected in this phase; the teammate must confirm the proposed collection map.

One transaction creates session metadata and copies then-current sharing defaults,
filtered to currently approved memberships with no pending cleanup. It reads the
settings revision so default changes serialize with creation. Existing sessions
are never initialized on read or retry. Matching creation retries preserve owner
names, sharing edits, end time and other mutable metadata; conflicting original
owner/start content returns `SESSION_ID_CONFLICT`. A server-only
`session_creations/{session_id}` fingerprint preserves the original instant for
retry comparison, including nanoseconds, while stored Firestore timestamps are
normalized to its microsecond precision. Legacy sessions without a receipt match
on owner and their existing stored start instant and are left untouched.

### Confirmed bulk replacement

Settings uses the current group checklist for **Apply to all existing completed
sessions**. It does not implicitly save defaults. Preview validates the groups and
returns names, exact completed count, a fingerprint and a fresh retry key. The
confirmation explicitly names groups, warns that custom lists are replaced and
excludes open recordings. Submission rechecks the same membership generations,
session IDs and sharing revisions. A changed preview returns
`409 BULK_PREVIEW_CHANGED` and requires a new preview/confirmation.

The server snapshots at most 5,000 owned sessions per preview; larger accounts get
an explicit error with no changes. The saved job contains only completed targets
from that confirmed snapshot. Later-completed/new sessions are not added. One
active bulk job per owner is allowed. Reusing an idempotency key with identical
input returns the same job; changing its input is rejected. Private request
receipts survive refresh and job retries. The client preserves the exact approved
request after a lost/transient response, offering **Retry submitted update**.

The retry-enabled `sessionSharingBulk` Firestore trigger updates one target per
bounded transaction, recording progress and revision together. Duplicate delivery
and worker retry resume from that committed position and never apply a target
twice. A target edited after confirmation is skipped, preserving the newer owner
choice; the job reports updated/skipped/processed counts. Every transaction checks
owner role and approved membership generations. Leave/removal/rejoin cannot cause
a delayed job to restore old grants. Invalidated membership blocks remaining work,
with the committed partial counts and explanation retained. Transient worker
failures retry from progress. Job results are owner-only and audit requested and
completed operations; neither job APIs nor direct clients expose target internals.

Settings polls only while visible and a job is running, stops on leaving, and
reloads recent jobs when reopened. Queued/running is not presented as completion;
completed-with-skips and stopped work show the actual counts. The job continues
server-side if the page closes. Leaving a group uses the existing recoverable
cleanup, removing defaults and all session grants and advancing revisions. Rejoin
never restores them. Direct Firestore remains deny-all. A new owner/time/job-ID
index supports recent job reads; bulk target arrays are excluded from indexing.

### Review locally

Use the [synthetic accounts](#synthetic-review-data), with existing seeded recordings.
Sign in as `noa@example.test`. Open an owned History session's details → **Group
sharing**; choose North, South, both or neither. `amir@example.test` can see only
currently shared North history; `dana@example.test` sees permitted South history.
Coaches keep approved-group access independently. In Settings, manage the open
recording's list, then preview a bulk update on completed recordings and watch
its result. Saving defaults alone must leave existing lists unchanged. These are
emulator/synthetic checks, not evidence of controller integration or deployment.

## Layout editor

The shared [layout catalog](../contracts/layouts.json) owns widget types, minimum
sizes, default templates and grid limits. Layout documents use `schema_version=1`,
`widgets` (stable `widget_id`, `type`, typed `settings`) and `arrangements` keyed
by wide/medium/narrow. Grid cells contain `widget_id`, `x`, `y`, `w`, `h`. At most
20 widgets and 12,000 UTF-8 bytes are accepted; each grid has at most 200 rows and
widgets may be at most 20 rows high. Columns are 12 at widths ≥1200 px, 8 at
768–1199 px, and 4 below 768 px. The client uses 64 px rows with 12 px gaps.
Missing arrangements derive deterministically from wide visual order; saving a
change to one breakpoint preserves the others.

Every read, save and reset checks the account's role and derives ownership from
its mapped application UUID. Telemetry and admin-log widget catalogs are scoped
to their contexts. Metric keys, supported unit overrides, precision, source slots,
settings fields, bounds, complete placement lists and non-overlap are validated
before commit. Arbitrary endpoints/executable settings and session UUID bindings
are rejected. Source bindings are `focus`, `selection` (chart/table only) or
`slot_1` through `slot_4`. No layout operation grants permission to measurements.

Missing layouts return revision 0 and user-preference-based defaults without a
write. Explicit saved empty layouts stay empty. `PUT` compares `expected_revision`
transactionally and advances it on success; reset retains the layout UUID and
also advances the revision. Saved widget settings are not replaced by later
preference changes. New widgets copy defaults at creation; a null unit override
continues to use the user's default speed unit. Account switching and reopening
read the account's own saved layout. Firestore rules and existing indexes already
cover these document paths; no new index or direct client access is introduced.

The client edits an isolated draft, snaps drag placement and pushes collisions
downward, offers keyboard/touch Move up/down and Resize controls, supports
Configure/Duplicate/Remove and five-second Undo, and confirms Reset/unsaved exits.
Invalid placement preserves the last valid grid. Save failures preserve the draft;
a 409 offers explicit Reload saved layout or Review and retry against the reviewed
revision. Cancel restores the saved document. Layout writes create server audit
records. Settings can open any permitted layout for editing, including History
and admin log layout previews.

Live charts use each widget's metric/window/source settings, deduplicating equal
requests within a refresh. Source slots retain their original view assignments;
unavailable slots show “Select a surfer” and never redirect to another surfer.
Widget unit overrides are labeled. The Map block remains empty and loads no tiles.
History uses the same widgets against the shared playback cursor. Admin log layouts bind the log table and details widgets to authorized log pages.

## Admin logs

Live and Historical Logs read the same `system_logs` collection. Every page,
detail and initial SSE connection checks the current admin role. Each two-second
SSE invalidation revalidates authentication and the role; streams rotate after
45 seconds. SSE carries no records or credentials. The client reconciles through
REST after invalidations/reconnection and polls every five seconds as fallback.
Historical views also recheck permission and clear cached rows/details on loss.

`GET /logs` accepts `mode=live|catchup|history`, `producer_id`, `component`,
comma-separated `levels`, `event_code`, case-insensitive message substring, and
`session_scope=all|session|none` (with `session_id` for one session). Historical
queries require inclusive full `from`/`to` timestamps and use
`time_basis=occurred_at|uploaded_at`, defaulting to occurrence time. Live and
catch-up always use server upload time, so an old occurrence uploaded now appears
live. An empty levels string matches nothing. Optional `limit` is 1–100 matches.

Queries scan at most 200 candidates per request, filtering server-side. An empty
page can still have `next_cursor`; consumers must continue. The four composite
indexes cover occurrence/upload time plus log UUID in both directions. Message,
context, stack and the private receipt are excluded from single-field indexing.
This bounded scan avoids an index for every filter combination, but selective
searches can require many reads; production query cost/performance still requires
measurement.

Opaque cursors bind the account, filters, time basis and finite high-water tuple.
Catch-up uses `since` from the prior live response and preserves it while following
`next_cursor`. Native timestamp precision plus UUID orders pages. Each recovery
replays the entire boundary timestamp, deduplicating IDs to include later arrivals
with lower UUIDs. The client completes every catch-up page before declaring the
view current. It initially shows 100 matches and retains at most 1000 rows;
historical pages replace those rows. Recovery is bounded to 1000 pages and 100000
tracked IDs; exceeding either prompts refinement/reload without claiming success.
Transport status never establishes controller health.

Pause freezes rows and selected details while counting new matches. Resume
replays the paused interval before following uploads again. Rows being inspected
while scrolled stay anchored until **Show latest**; status/count areas reserve
space. Selected details survive incoming records and row eviction. These caches
remain in memory only and clear when hidden, signed out or access is revoked.

The [log registry](../contracts/logs.json) remains proposed pending controller
confirmation. Unknown levels/components map to `UNKNOWN`/`OTHER`, retaining their
original values in context. Messages, context and stack traces render as plain
text. The internal `acceptLog` helper bounds input to 32 KiB, sanitizes sensitive
context keys/Bearer values, assigns a server acceptance timestamp and stores a
private `_ingest_fingerprint`. Identical retries preserve upload time; conflicting
content under an existing ID is rejected. Application audits also use server
upload timestamps. There is no public log-upload route, deletion or remote action.
Controller log uploads remain disconnected.

### Synthetic log review

With the emulators running, from `cloud/`:

```sh
GCLOUD_PROJECT=demo-aerovision FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 FIRESTORE_EMULATOR_HOST=127.0.0.1:8280 npm run seed:logs
```

This helper refuses other projects/hosts. It creates 200 stable synthetic records
from producer `synthetic-pi-review`, including delayed occurrences, unfamiliar
enums and logs without sessions. Reruns preserve IDs, content and upload times.
Add `-- --seconds 120` to emit approximately one additional synthetic log per
second for a bounded review (maximum 900 seconds).

Use a [provisioned admin](#trusted-admin-provisioning) at
`http://127.0.0.1:5050/?screen=liveLogs` or `?screen=historicalLogs`. On the
existing local review fixture, `admin@example.test` / `Synthetic-review-123!`
is the synthetic admin; these accounts are not created by the log helper.
Filter the producer, inspect a row, scroll, Pause/Resume, search a full historical
range by either time basis, and edit/save the two independent admin layouts.
Clear filters restores saved log defaults and never removes records.

## Trusted admin provisioning

Use an existing verified, enabled Firebase Auth account, either without an
application profile or with a coach profile. Surfer accounts cannot be promoted
in place because that would conflict with their session/membership role.

With the interactive emulators running, from `cloud/`:

```sh
FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 FIRESTORE_EMULATOR_HOST=127.0.0.1:8280 npm run provision-admin -- --project demo-aerovision --uid AUTH_UID --name "Administrator"
```

The script preserves an existing application UUID and revokes refresh tokens;
sign in again afterward. Production execution requires trusted Application Default
Credentials and an explicit `--confirm-project PROJECT` matching `--project`.
Cloud Functions uses its managed service identity. Keep service credential files
outside Git and client applications; the client only receives public Firebase
configuration and its own sign-in tokens.

## Proposed collections and controller boundary

### Local controller ingestion

Checkpoint 9B implements the [controller wire contract](../contracts/controller-integration.md#proposed-rest-operations)
on `demo-aerovision` and `demo-aerovision-test` only. Routes require
`FUNCTIONS_EMULATOR=true`, an allowlisted demo project and both Auth/Firestore
emulator hosts. Other environments do not mount the routes. Production
authentication/pairing remains open; no production upload is connected or deployed.
The hub guide records the separate local physical Pi preview.
The local prototype uses a verified surfer's Firebase ID token, deriving the
application owner from the server UUID mapping on every request and retry.

Start creates the session, immutable creation receipt, initial sharing and
controller state in one transaction. End stores the immutable original end
instant/reason and a receipt. Samples and end serialize on the same controller
state document; accepted samples must fall within the original capture bounds.
Boundaries and fingerprints retain the original timestamp precision even though
Firestore values use microseconds. Equivalent UTC offsets retry identically.
Legacy sessions are never adopted or overwritten through these routes.

One stream batch holds 1–50 samples and at most 128 KiB of JSON; other API routes
retain their 16 KiB limit. Validate every sample before writing any of them.
Global private sample receipts prevent UUID reuse across sessions/streams; global
batch receipts retain the original acknowledgment if a response is lost. A
conflict rejects the entire batch. New grouping can acknowledge existing samples
without advancing freshness. Only new telemetry sets `last_received_at` to server
commit time, also invalidating the existing historical manifest. Immutable
receipts are retained with the data; pruning/retention must preserve retry safety.

The controller's private state and receipts have no application query indexes;
they are fetched by document ID. Existing sample/session indexes serve the
dashboard. Direct Firestore access remains denied for every client role, including
the new receipt paths. No browser or controller gets administrator credentials.

Run `npm test` for the isolated emulator scenario: create offline payloads, submit
start/end, then accept the three buffered sample streams and read them through
the dashboard history API. Further cases cover lost-response retries, races,
conflicts and revoked access. These are synthetic backend checks; they do not
exercise a Pi disk, physical gestures or actual Wi-Fi interruption. Checkpoint 9D
also passes the guarded Kotlin-to-Firebase replay harness; its run command and
coverage live in the [hub verification guide](../raspberry_pi_hub/README.md#verification).

This collection mapping remains an application proposal until the controller
teammate confirms it. Firestore has no relational foreign keys; backend writes
must enforce references and transactional invariants.

| Document path | Contents |
| --- | --- |
| `auth_identities/{firebase_uid}` | Server-controlled stable application UUID mapping |
| `users/{user_id}` | User profile |
| `groups/{group_id}` | Name and Head Coach UUID |
| `relations/{group_id}_{user_id}` | One membership per group/user pair and its revision |
| `invitations/{token_hash}` | Group, issuing Head Coach and expiry |
| `membership_cleanup/{group_id}_{user_id}` | Current sharing-cleanup job and status |
| `cleanup_jobs/{job_id}` | Recoverable cleanup cursor |
| `sessions/{session_id}` | One surfer's session metadata and sharing revision |
| `session_creations/{session_id}` | Immutable internal creation retry fingerprint |
| `sessions/{session_id}/controller_state/recording` | Private full-precision capture bounds, latest sample instant and immutable start/end receipts |
| `controller_samples/{sample_id}` | Private global sample UUID ownership/content receipt |
| `controller_batches/{batch_id}` | Private immutable batch fingerprint and acknowledgment |
| `sharing_jobs/{job_id}` | Confirmed targets, progress, counts and outcome |
| `sharing_bulk/{user_id}` | Current/last bulk job for concurrency control |
| `users/{user_id}/sharing_requests/{request_uuid}` | Private bulk idempotency receipt |
| `sessions/{session_id}/atlas_samples/{sample_id}` | Atlas sample, using `heading_deg` |
| `sessions/{session_id}/heart_rate_samples/{sample_id}` | Heart-rate sample |
| `sessions/{session_id}/motion_samples/{sample_id}` | Motion sample |
| `sessions/{session_id}/group_access/{group_id}` | Peer-sharing entry |
| `users/{user_id}/default_share_groups/{group_id}` | New-session sharing default |
| `user_settings/{user_id}` | Settings and revision |
| `users/{user_id}/layouts/{context}` | Layout and revision |
| `system_logs/{log_id}` | Global log, including logs without a session; private ingestion fingerprint excluded from responses |

**Production uploads remain disconnected.** Session/sample upload routes exist only in
the demo emulators; no controller log upload route is implemented. The colleague owns the Pi implementation and its ingestion
integration. The [controller integration contract](../contracts/controller-integration.md)
now owns the proposed start/end/batch operations, durable recording and offline
recovery handoff. Production authentication must be settled before real backend
upload routes are enabled. The agreed requirements
for that future boundary are:

- Preserve stable session, sample and log IDs on retries. Accept identical
  content once and reject conflicting content under an existing ID.
- Connectivity loss does not end a session. Allow buffered uploads after
  `ended_at` is set. Store UTC instants using native Firestore timestamps.
- `received_at` is Pi reception time. `uploaded_at` and nondecreasing
  `last_received_at` use server acceptance time; identical retries do not reset
  original log upload times.
- Initialize sharing once, transactionally with session creation. A retry must
  never overwrite owner edits. No public session-creation route is introduced.
- Confirm heading reference, heel/trim signs, motion event timing, clock tolerance
  and crash recovery with the controller teammate before connection.
- Use the shared `LogLevel` enum. Agree component names, retaining `OTHER` as the
  fallback and preserving unfamiliar original values in context. Application
  audit logs currently use `OTHER` and identify their original component there.

## Verification

Build the client as above, then from `cloud/` run `npm test`. Tests start and stop
their own `demo-aerovision-test` project on separate ports (Auth 9199, Firestore
8180, Functions 5101, Hosting 5150). They reset only that test project's data,
never the interactive review accounts. The generated test config reuses the real
rules, indexes and Hosting rewrites. All fixtures are synthetic.

The 83 emulator tests cover registration restrictions, authentication, verified
consent, invitation scope/expiry, pending-member isolation, multi-group access,
stale and concurrent mutations, Head Coach transfer, recoverable sharing cleanup,
trusted admin provisioning, pagination/privacy, SSE via Hosting with access
revocation, direct Firestore denial, settings persistence across sign-ins and
independent clients for all roles, concurrent-save conflicts, input/role validation,
sharing-default concurrency, private layout resets and disconnected uploads.
Session checks cover common-group deduplication, shared-history grants/revocation,
owner-only naming, own-history retention, inclusive date bounds, upload health,
more than thirty owners and sub-millisecond pagination. Telemetry checks verify
independent latest values, null/zero/invalid/future readings, exact raw time bounds,
retry-ID deduplication, min/max/null envelopes, late uploads, four-surfer limits,
all-or-nothing authorization, ended sessions, and SSE reconnect/revocation through
Hosting. Layout checks add all-role persistence/re-login, account isolation,
context restrictions, invalid sources/units/geometry, conflicting saves, empty
layouts, default-vs-explicit preferences and persistence of every telemetry widget,
including the empty Map. History checks cover full-date overlap across all selections,
zero-duration rejection, inclusive endpoints, no future fill, equal-time ID ties,
per-stream age limits, motion timestamps, later buffered uploads, sample stepping
and shared-surfer REST/SSE revocation. Manifest checks verify whole-selection
privacy, version stability/change and shared access revocation on batch pages. These are synthetic checks, not controller-ingestion evidence. Admin
tests sign in again after provisioning to respect refresh-token revocation. Flutter checks and
their coverage are documented in the [client guide](../flutter_app/README.md).

Sharing checks add owner/peer/coach/admin isolation, open-session configuration,
empty lists, concurrent writes, default/session independence, atomic initialization,
nanosecond retry receipts, legacy preservation, preview invalidation, real trigger
completion, private job reads, idempotency conflicts, skipped newer edits,
interrupted/duplicate worker delivery and membership cleanup/rejoin protection.

Log checks cover all-route admin isolation, no-session records, idempotent
acceptance/conflicts, redaction and unknown enum preservation, late uploads,
equal-timestamp lower-ID arrivals, native-precision paging, cursor binding,
finite catch-up boundaries, empty candidate pages, historical time bases and
filters, plain-text payloads, limits, and REST/SSE role revocation. A local Hosting
smoke check also read the synthetic log fixtures and rejected coach access.
Production indexes and sustained browser/controller performance remain unverified.

Controller checks add emulator-only route gating, verified-surfer isolation,
atomic sharing initialization, immutable start/end acknowledgments, buffered
uploads after end for all streams, dashboard history reads, concurrent/repeated
receipts, mixed existing/new batches, whole-batch rollback, native-precision
fingerprints and equivalent offsets, inclusive bounds, sample/end races, payload
limits, global ID conflicts, legacy-session protection, direct receipt denial,
account disabling/role changes and historical version invalidation. These backend
tests do not establish hardware behavior; see the
[hub verification](../raspberry_pi_hub/README.md#verification) for device evidence.

Runtime dependency audit reports zero vulnerabilities. The development-only
Firebase CLI has upstream dependency advisories; its high-severity `tar` issue is
patched with a CLI-scoped Node 22-compatible override. Thirteen moderate
development-only advisories remain. Remaining advisories and
CLI upgrade compatibility must be reviewed before production tooling is approved;
do not apply the audit tool's forced downgrade to an older Firebase CLI blindly.
