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
Head Coach. Live, History and log destinations explicitly show unavailable states
until their implementation phases; they do not generate example telemetry.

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

Twenty synthetic widget tests verify account and Settings rendering at 390, 834
and 1440 px, public roles, consent, role navigation, focus trapping/return, menu
close controls, theme/unit cancellation, failed writes, conflict reload/review,
unsaved-change prompts and layout reset confirmation. Server security is
exercised separately by the backend emulator suite. Browser rendering of sign-in
and the connected Groups/email-verification state was observed locally in Phase 1.
The native refresh/close warning has not been manually verified in Phase 2.
This is not evidence of production deployment, hardware integration or sustained
telemetry performance.
