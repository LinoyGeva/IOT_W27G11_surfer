# AeroVision web client

Verified surfers can open **Connect a device** for the Android Chrome BLE/Wi-Fi
prototype. Pi Wi-Fi is optional for Bluetooth discovery. Pairing requirements,
current limits and the hardware test sequence are documented in the
[provisioning contract](../contracts/wifi-provisioning.md). Automatic current-surfer, coach-selected group surfer and admin-selected any-surfer assignment follows the [account contract](../contracts/controller-accounts.md), including role-specific Home behavior and sequential coach setup. The
[equipment extension](../contracts/phone-equipment.md) adds Pi-owned Glasses,
Atlas and HR selection, connection status and reviewed Finish. Phone Wi-Fi
controls are available on an explicitly provisioned managed Pi, as described in
the provisioning contract; phone recording controls are a later checkpoint.

Firebase release builds use content-hashed web bundles and an inline Flutter
bootstrap. Hosting revalidates the entry HTML and legacy startup scripts so a
reload picks up a new deployment without clearing sign-in/browser storage.

The client provides Firebase sign-in/registration, password visibility/reset, email
verification, interrupted-profile recovery, own profile editing, groups,
invitation preview/consent, member/request management and Head Coach transfer.
Only coach and surfer appear in public registration. Admin provisioning and
server authorization are described in the [backend guide](../cloud/README.md).

The client uses Firebase Authentication and the backend REST API. It has no
Firestore client dependency or direct database access. SSE notifications cause
fresh reads, including after reconnect; account changes discard old responses
and close subscriptions. A membership removal clears the inaccessible detail
view's members and requests.

Phase 2 adds a closed-by-default overlay menu with role-specific destinations.
The drawer traps keyboard focus and closes with its buttons, backdrop or Escape,
then returns focus to the hamburger. Group Management appears only for a current
Head Coach. Admin accounts also have Live Logs and Historical Logs destinations.

Settings is a dedicated page for every role. It loads persisted preferences at
sign-in, initializes the timezone from the browser on first use (UTC fallback),
and defaults to Light A and km/h. Dark B and unit previews are temporary until
saved. Profile, display settings and surfer sharing defaults have separate,
labeled save actions; Cancel restores the saved values. Unsaved drafts prompt
before internal navigation/sign-out and request the browser's native warning on
refresh or closing the tab. Theme changes preserve the shell and its page state.

Display settings include ordered default metrics, per-metric precision, recent
chart window and searchable timezones. Admins also receive log display defaults;
surfers receive approved-group sharing defaults. Sharing and display settings
share a revision counter. Conflicts preserve the draft and offer Reload saved
version or Review and retry; reviewing sharing never silently approves an older
display draft. Saved layouts list permitted contexts and support confirmed resets
with revision checks. The layout editor and Phase 7 sharing workflow are described below.

Phase 3 adds Live/History session browsing: group and surfer filters, inclusive
UTC start-date filters, matching-group badges, upload activity and session details.
Times use the saved timezone. Surfer History has My sessions and Shared with me.
Selections use session IDs, remain across filters and allow at most four surfers,
one session each. Refresh/reconnect rechecks selected sessions and updates group
badges or removes inaccessible data. Background reconciliation retains loaded
pages; stale requests cannot replace newer filter results. Session names are
editable only by their owner and may be cleared to restore the default title.

Copy session link produces `?screen=live|history&session=<uuid>`. Opening it after
sign-in performs an authorized read; unavailable sessions disclose no details.
Private telemetry is not stored in browser storage. The session picker feeds live
and historical viewing. It does not generate measurements.
See [synthetic review accounts](../cloud/README.md#synthetic-review-data).

Phase 4 adds **Open view** to Live selection. Its initial layout shows
speed, heart rate, heel and trim cards, recent charts, a recorded-values table,
per-stream status and raw motion axes. Each reading has its own stream timestamp;
missing newest fields do not carry old values forward. Zero remains numeric.
Status distinguishes never received, fresh, delayed, stale and timing issues.
Speed follows the user's saved/previewed unit; precision follows metric preferences.

A view supports four surfers, stable colors, focus, Compare/Split and full screen.
Narrow screens show the focused surfer without shrinking multi-surfer charts.
Chart windows are 1/5/15 minutes. New charts copy the saved preference (five
minutes for a new account); each saved widget then keeps its explicit settings.
Change a chart metric/window in its Configure dialog and Save layout.

Freeze copies the displayed window while transport, uploads and authorization
checks continue. Back to live fetches a new snapshot and the whole visible chart
window before switching. A session end offers Open history while other selected
surfers continue. Reconnect and polling perform the same full-window recovery,
including late samples; the latest cards never come from chart bucket means.
Current/frozen buffers are bounded and cleared on revocation or closing/hiding the
view. No private telemetry is persisted in browser storage. Chart failures stay
local to the affected surfer's chart, and sync state stays separate from transport.
Use the [synthetic telemetry producer](../cloud/README.md#synthetic-telemetry-review)
for review; real Pi ingestion remains disconnected.

Phase 5 adds one shared **Edit screen** workflow for every permitted context.
Live and History render saved widgets against authorized data; admin Logs bind
table/details widgets to authorized log records. Settings → Saved
layouts → Edit can also open any permitted context. Defaults include four cards,
a chart, values table and data status; admin defaults include log table/details.
Explicitly saved empty layouts remain empty.

The editor supports searchable Add widget, Configure, Duplicate, Remove with
five-second Undo, confirmed Reset, Save and Cancel. Drag handles snap to a
12/8/4-column grid and push collisions downward without overlap. Widget menus also
provide Move up/down and Resize for keyboard/touch use. Escape cancels an active
drag. Each breakpoint keeps its own arrangement; missing ones derive from wide
visual order. Invalid drops leave the previous placement intact.

Metric cards keep explicit precision and optional unit overrides; “Use my default”
clears the override. Charts keep metric, window, legend and logical source settings.
Tables keep ordered metrics/columns and source choices. Admin log widgets retain
column/filter/sort/wrapping configuration for the loaded log records.
The Map option adds only an empty “Map — future feature” block. No tiles, tracks,
board animation or generated measurements are loaded by widgets.

Edits preview locally until Save persists the whole document with its revision.
Failed saves preserve the draft. Conflicts offer Reload saved layout or an explicit
Review and retry; Cancel restores saved state. Navigation and browser close/refresh
warn about unsaved changes. Live selections, sensor state and freeze state are
separate from layout drafts. New widget defaults do not overwrite existing explicit
settings. Logical selection slots never persist private session UUIDs and missing
slots stay unbound. Identical chart queries share one bounded cache entry; a widget
failure remains local. Returning to Live reloads its saved layout, including resets
made in Settings.

Phase 6 adds **Open view** to History for coaches, administrators and surfers.
History loads the complete selected recordings in batches, then opens **Variable
graphs** with one full-range plot per registered variable. Scroll vertically among
plots; tap or drag horizontally on a graph, or use the common timeline, to position
all values at one UTC time. Play/Pause, 0.25/0.5/1/2/4x rates, ten-second jumps,
focused sample steps, Go to time, segments, Loop and Reset range all run locally.
There are no per-tick or seek requests and no loading placeholders while scrubbing.
Curves preserve gaps and nulls; numbers never interpolate or use future samples.

**Dashboard** keeps the saved single/multi layout editor and logical source slots.
Its historical charts also use the full range; their configuration explains this
instead of offering a Live window. Live keeps its configurable 1/5/15-minute windows.
Background permission/version checks reload samples only when a recording changes.
Manual Refresh records forces a complete reload. Cached raw samples stay in memory
and are cleared on revocation, hiding or closing. Status/progress/messages reserve
their space, preserving plot positions and scroll offset as updates arrive.
Browser loading limits and late-upload detection are specified in the
[backend playback guide](../cloud/README.md#historical-playback).

Go to time and segment inputs accept `YYYY-MM-DD HH:mm:ss` in the saved display
timezone, or an ISO timestamp with explicit `Z`/UTC offset. Invalid calendar dates
and bounds are rejected. Browser timezone conversion rejects nonexistent DST
times and asks for an explicit offset for ambiguous times. Native test/runtime
fallback supports UTC or explicit offsets; this application targets the web.

Change selection retains playback time when reopening, clamping only if needed.
Focus and original logical source slots stay separate; removing a surfer never
redirects its widgets. Edit screen uses separate single/multi history layouts.
Settings updates preserve playback time. Segment loops require explicit positive
bounds; playback pauses at the active endpoint by default. No interpolation,
analysis, maps or recording controls are added. Backend timing, recovery and
[synthetic review commands](../cloud/README.md#synthetic-playback-review) are
maintained in the backend guide.

Phase 7 adds **Group sharing** to owned History details and **Manage session
sharing** in surfer Settings for both open and completed recordings. The dialog
loads approved group names, supports an empty peer list, saves using the session
revision and preserves failed/conflicting drafts. Cancel/back confirms discarding
changes. Conflict controls explicitly Reload saved version or Review and retry.
The explanation distinguishes independent coach access from ended-only peer access.

Settings also provides **Apply to all existing completed sessions**, using the
current checklist without silently saving defaults. Preview/confirmation shows
group names, completed count, replacement of custom lists and exclusion of open
sessions. The server job reports queued/running/completed/stopped and actual
updated/skipped/processed counts. Lost/transient submission responses retry the
exact same confirmed payload and key. Job polling stops while Settings is hidden;
returning reloads recent progress. Server work continues after closing the page.
New-session initialization is internal backend integration only. Details, limits
and the [review workflow](../cloud/README.md#session-sharing) live in the backend
guide. Pi uploads and production deployment remain disconnected.

Phase 8 connects **Live Logs** and **Historical Logs** for admins. Each view uses
its own saved layout. Filters include producer, proposed component registry,
levels, event code, message substring and all/one/no-session scope. History adds
full date/time bounds in the saved timezone and Occurred/Uploaded time basis.
Clear filters restores saved log defaults. Table column order, sorting, wrapping
and widget level filters remain configurable; sorting applies to loaded rows.

Live starts with 100 matching rows, follows server upload time and completes
paginated recovery after reconnect. Pause freezes rows/details while counting new
matches; Resume recovers the paused interval. At most 1000 rows remain in memory.
Scrolling holds the inspected rows until **Show latest**, and selected details
survive incoming records and eviction. Status/count areas reserve space to avoid
moving the table. History uses explicit First/Next pages with no automatic data
replacement. Permission checks clear rows and details, including held scroll data,
on revocation. Messages, formatted context and nullable stack traces are selectable
plain text. No private log cache is written to browser storage.

For synthetic records, local URLs and a bounded live producer, see the
[log review guide](../cloud/README.md#synthetic-log-review). Real controller
integration and sustained browser performance remain future verification work.

## Run and verify

From this directory:

```sh
flutter pub get
flutter analyze
flutter test
flutter build web --release
```

Then start the [Firebase Emulators](../cloud/README.md#run-locally) and open the
Hosting URL. The default build connects only to the local Auth emulator and the
same-origin `/api/v1` backend. Public compile-time configuration belongs in the
[parameter catalog](../Parameters/README.md#dashboard).

For the real Firebase project, use the [separate build command](../cloud/README.md#real-project-build).
It keeps the emulator preview separate and prepares a deployment configuration;
it does not deploy or connect Pi uploads.

For development with hot reload, start the emulators and run:

```sh
flutter run -d web-server --web-port 5555 --dart-define=API_BASE_URL=http://127.0.0.1:5001/demo-aerovision/europe-west1/api/api/v1
```

The backend permits these localhost development origins only in the emulator.
The verified review path is the release build through Firebase Hosting; the
hot-reload command has not been exercised in this phase.

120 synthetic client tests verify account and Settings rendering at 390, 834
and 1440 px, public roles, consent, role navigation, focus trapping/return, menu
close controls, theme/unit cancellation, failed writes, conflict reload/review,
unsaved-change prompts and layout reset confirmation. Session checks cover
selection limits/deduplication, cross-group retention/revocation, stale responses,
empty-page recovery, direct links, owner naming, failed-write drafts and the three
viewport widths. Live checks add independent freshness/unit conversion, frozen
values and resume recovery, permission changes, isolated chart errors, stale
responses, bounded four-surfer refreshes, ended sessions, temporary-window save
conflicts, SSE/polling recovery and subscription cleanup. Transport tests exercise
header authentication, fragmented SSE parsing, reconnection and access revocation.
Layout tests cover deterministic geometry/derivation, breakpoint preservation,
duplicate/configure/remove/undo, defaults, local Cancel, failed/conflicting saves,
review/reload, actual drag placement, Escape, discard prompts, role-filtered
catalogs at all three widths, isolated widget errors, stable empty source slots,
and independent/deduplicated chart windows. Playback tests cover atomic shared
cursors, whole-session pagination and adjacent 24-hour chunks, ID deduplication,
no requests during scrubbing/playback, monotonic rates, endpoint clamping,
segments/loop, overlap changes, version-based reloads, batch cancellation and
atomic publication, raw-cache revocation, loading limits, timezone/DST validation,
date dialog errors, graph tap/drag, full-range configuration and fixed plot/scroll
geometry during updates at narrow/wide widths.
Sharing checks cover approved groups, empty-list persistence, discard confirmation,
conflict draft retention and reviewed retry/reload, open recordings, narrow/wide
management, bulk confirmation/cancellation, queued versus completed counts and
identical retry after an uncertain submission.
Log checks cover initial limits, complete paginated catch-up, late uploads,
same-time ties, pause/count/resume, row bounds and stable details, stale filter
responses, role-revocation cache clearing, historical paging/permission checks,
SSE/polling cleanup, fractional ISO date inputs, narrow/wide saved layouts,
plain-text details and scroll anchoring during updates.
Server security is
exercised separately by the backend emulator suite. Browser rendering of sign-in
and the connected Groups/email-verification state was observed locally in Phase 1.
The native refresh/close warning has not been manually verified in Phase 2.
Phase 8 passed client checks and a release web build. Native Chrome automation
previously timed out, so browser-level layout interactions, native close/refresh warnings and full-screen
behavior remain manual review steps.
This is not evidence of production deployment, hardware integration or sustained
telemetry performance.

Admin Live/History browsing uses all groups and surfers, organized as group → surfer → session, with an Ungrouped branch. A surfer belonging to multiple groups can appear in multiple branches; selection still uses one original session UUID and one session per surfer. Coach membership and surfer sharing rules remain unchanged. The [logging catalogue](../contracts/logging.md) explains saved audit events versus controller diagnostics that are not yet uploaded.
