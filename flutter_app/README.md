# AeroVision web client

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
Head Coach. Log destinations show unavailable states until Phase 8.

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
with revision checks. The layout editor remains Phase 5; per-session sharing,
bulk apply and session initialization remain Phase 7.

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
Private telemetry is not stored in browser storage. The session picker feeds live viewing; historical playback remains Phase 6.
It does not generate measurements.
See [synthetic review accounts](../cloud/README.md#synthetic-review-data).

Phase 4 adds **Open view** to Live selection. Its fixed initial layout shows
speed, heart rate, heel and trim cards, recent charts, a recorded-values table,
per-stream status and raw motion axes. Each reading has its own stream timestamp;
missing newest fields do not carry old values forward. Zero remains numeric.
Status distinguishes never received, fresh, delayed, stale and timing issues.
Speed follows the user's saved/previewed unit; precision follows metric preferences.

A view supports four surfers, stable colors, focus, Compare/Split and full screen.
Narrow screens show the focused surfer without shrinking multi-surfer charts.
Chart windows are 1/5/15 minutes, initially the saved default (five minutes for a
new account); changes save with the Settings revision. Failed/conflicting saves
leave the temporary choice active and report that it was not persisted. The
layout editor remains unavailable until Phase 5.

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

Forty-seven synthetic client tests verify account and Settings rendering at 390, 834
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
Server security is
exercised separately by the backend emulator suite. Browser rendering of sign-in
and the connected Groups/email-verification state was observed locally in Phase 1.
The native refresh/close warning has not been manually verified in Phase 2.
Phase 4 passed client checks and a release web build. Native Chrome automation
previously timed out, so browser-level live interaction and native full-screen
behavior remain manual review steps.
This is not evidence of production deployment, hardware integration or sustained
telemetry performance.
