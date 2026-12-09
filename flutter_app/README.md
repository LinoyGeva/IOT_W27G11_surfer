# AeroVision web client

Phase 1 provides Firebase sign-in/registration, password visibility/reset, email
verification, interrupted-profile recovery, own profile editing, groups,
invitation preview/consent, member/request management and Head Coach transfer.
Only coach and surfer appear in public registration. Admin provisioning and
server authorization are described in the [backend guide](../cloud/README.md).

The client uses Firebase Authentication and the backend REST API. It has no
Firestore client dependency or direct database access. SSE notifications cause
fresh reads, including after reconnect; account changes discard old responses
and close subscriptions. A membership removal clears the inaccessible detail
view's members and requests. Settings, role navigation and saved appearance are
Phase 2; telemetry screens belong to later phases.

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

For development with hot reload, start the emulators and run:

```sh
flutter run -d web-server --web-port 5555 --dart-define=API_BASE_URL=http://127.0.0.1:5001/demo-aerovision/europe-west1/api/api/v1
```

The backend permits these localhost development origins only in the emulator.
The verified review path is the release build through Firebase Hosting; the
hot-reload command has not been exercised in this phase.

Six synthetic widget tests verify account form rendering at 390, 834 and 1440 px,
absence of public admin registration, required input feedback, and verification
plus explicit invitation consent. Server security is exercised separately by
the backend emulator suite. Browser rendering of sign-in and the connected
Groups/email-verification state was also observed locally. This is not evidence
of production deployment, hardware integration or sustained telemetry performance.
