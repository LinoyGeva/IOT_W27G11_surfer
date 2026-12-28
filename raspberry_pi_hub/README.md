# Android hub

The native Android application integrates **live Garmin HRM + Vakaros Atlas data
with the Maverick HUD**, extending the session UI from `ab0c7f1` with a fifth metrics page. An optional
explicit simulator remains available. Checkpoint 9C adds durable local recording
and tap-to-start/pause/resume. Checkpoint 9D adds authenticated, recoverable uploads to the
local Firebase Emulators in configured debug builds. Explicit online builds use
the configured Firebase HTTPS backend; unconfigured builds do not upload.
The PU is the Android Pi screen; the coach Flutter client remains a separate
component. The [controller contract](../contracts/controller-integration.md)
owns the shared lifecycle and backend boundary. Initial hardware checks are
recorded under [Verification](#verification); checkpoint 9E remains in progress.

`main/` owns session state, live-source freshness, shared BLE lifecycle, the
foreground receiver, application clock, local recording/outbox, simulation and the PU Activity. `garmin_hrm/` owns the SIG
heart-rate decoder/adapter; `vakaros_atlas/` owns the Atlas decoder/adapter.
`maverick/` owns HUD
geometry, SDK rendering, the offline preview and touch translation. Gradle maps
these flat directories to one application, following
[Architecture](../Documentation/ARCHITECTURE.md). Tests use `tests/unit/` and
`tests/android/`. Kotlin sources use AGP 9's
[Kotlin source sets](https://developer.android.com/build/migrate-to-built-in-kotlin#configure-kotlin-source-sets).

Layouts and controls preserve the existing session UI and shared native SDK/PU
preview scene.

## Build and run

Requires JDK 17+, Android SDK platform 36 and the Gradle wrapper. The private
Everysight Maven repository requires `github.user` and `github.token` in this
folder's ignored `SECRETS.local.properties`, or `GITHUB_ACTOR` and `GITHUB_TOKEN`.
The token needs package read access. The bench fixture has independent local
credentials; never commit credentials into build scripts.

For glasses, keep `glasses_sdk.key` at the repository root. Gradle copies it into
generated assets; it remains ignored. Without a key, the PU preview and sensor reception
remain available, but SDK authentication requires a valid key.

From the repository root, using this workspace's local tool locations:

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$PWD/local_data/android-sdk"
export GRADLE_USER_HOME="$PWD/local_data/android-gradle"
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon assembleDebug testDebugUnitTest
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon installDebug
```

For the configured online build, add
`-PfirebaseConfig=../local_data/firebase/aerovision.web.json` to both Gradle
commands. The ignored file contains public client settings as described in the
[online guide](../cloud/README.md#online-deployment). Live Start works offline
using the Pi's date marked unverified when calibration is unavailable. An
unconfigured build supports capture with a configured owner and mock previews. Debug emulator
configuration is described under [Emulator synchronization](#emulator-synchronization).

Launch **AeroVision** on the Pi. The app requests Bluetooth permissions and
automatically connects to configured glasses. On a new installation it scans for
six seconds and connects to a single discovered Maverick; multiple matches open
a device picker. **Connect glasses** retries. The current HUD page is resubmitted
after authentication, independently of `simulatorEnabled`: mock values are sent
to the physical glasses and PU together. A disconnect leaves the session active. With glasses ready, the
PU shows SDK `PreviewView` output. Otherwise it shows the same scene through an
offline Canvas renderer; text rasterization can differ from the glasses.

### Live sensors

1. Wear the HR band; power on Atlas and glasses. Close the standalone fixtures,
   Connect and other receivers that might hold their connections.
2. Use **Select HR band** and **Select Atlas**. Each eight-second scan lists
   exact BLE addresses, with name/service hints. Use **Clear selection** to disconnect/unassign just that sensor. Confirm physical identity;
   hints never select a device automatically. The selected addresses are saved
   locally on this hub; use a different address for each source.
3. Leave **Mock data** off (the default). While the app is visible, each selected
   sensor scans for its saved address, connects, discovers services and enables
   notifications. Atlas acknowledges MAIN then AUX subscriptions before the
   `02 09 01` activation write, once per connection. Garmin enables `0x2A37`.
4. Check the status icons before **Start Session**. Idle/paused monitoring updates
   source readiness in memory without saving samples or creating a session. Links
   stay connected through Start/Pause/Resume/End. With phone setup enabled,
   equipment monitoring also continues without the Pi screen. Otherwise leaving
   the app stops idle monitoring; active recording continues in the
   foreground service. **Connect sensors** retries service
   startup after permission or foreground-start errors; connection failures
   retry automatically. End any open session before changing equipment.
   On Android 11, enable system location services for scanning.

The [connected-device foreground service](https://developer.android.com/develop/background-work/services/fgs/service-types#connected-device) owns both GATT links and a renewable partial wake lock,
so live acquisition continues when the Activity pauses or the display sleeps.
The application-owned Maverick SDK keeps receiving HUD frames independently of
the optional Pi Activity. The Activity attaches its preview/status listeners;
finishing/recreating it does not replace the SDK owner or end a recording.
The foreground sensor service is configured to continue after task removal;
this lifecycle still needs device verification. After process death/reboot, the
next app launch recovers durable records and closes any interrupted recording
at its latest durable reception time (start time if empty), leaving recording OFF.
Nothing fabricates readings for the downtime.

Phone equipment selection and its cancellation/Finish rules are owned by the
[equipment setup contract](../contracts/phone-equipment.md). Wi-Fi configuration
remains manual for this checkpoint; no Android device-owner change is made.

Each source has its own connection, timeout, retry and reception timestamp.
Disconnects clear only that source. Valid-packet silence makes its fields `--`
at the freshness limits in [Parameters](../Parameters/README.md), even if BLE
remains connected. Malformed/unrelated packets cannot refresh values. A
15-second setup/valid-data timeout closes the GATT and retries with bounded
backoff; obsolete GATT callbacks are ignored. Glasses also retry discovery/connection
after disconnects and receive the current page after authentication. SDK widgets
are updated only in the vendor's [`onUpdateUI` pre-draw callback](https://everysight.github.io/maverick_docs/ui-kit/ui-lifecycle/),
using the latest immutable frame and skipping unchanged formatted frames. Sensor
callbacks never mutate the widget tree alongside SDK drawing or queue old frames.

The production Garmin decoder ports the fixture's 8/16-bit BPM, contact, energy
and RR flag handling. A reported lack of skin contact or zero BPM makes HR
unavailable. The Atlas adapter uses native SOG in m/s and native U16 COG. It exposes the
separate heading field as HDG; heading is never substituted for COG. Heel/trim wrap into `[-180, 180)` without offsets
or filtering. The [protocol reference](../sensor_understanding/vakaros_atlas/README.md#main-live-packet-layout)
owns the field mappings and their validation status. No GNSS fix flag or device
observation timestamp is inferred.

Live source evidence is logged with `AeroVisionLive`, `input_mode=live`, local
session/generation, device address, UTC and monotonic **host reception** time.
It is not a recording schema or end-to-end latency measurement. Keep captures
under ignored `local_data/`; logs may contain personal readings/device identity.

```sh
adb logcat -T 1 -v time 'AeroVisionLive:I' '*:S'
```

## Controls and display

- **Start Session**, or a side tap with no open session: save a new local session, then
  turn the recording dot ON. Live mode opens the first available metrics page
  (Blank while waiting); mock mode opens HR.
- **Next page**, or a side swipe in either direction while recording:
  HR → course/speed → speed/heel/trim → Course–Heading Offset → blank → HR,
  retaining the same session.
  **A swipe while paused ends the session immediately**; the next tap creates a
  fresh session. Swiping with no open session does nothing. Long-tap has no
  recording action.
- **Pause recording**, or another side tap: drain accepted callbacks, then turn
  the red dot into amber pause bars. **Resume recording**, or a tap while paused,
  continues the same UUID and start time; no samples are captured during the pause.
- **End session**, next to **Sign out surfer**, confirms the final end for an
  active or paused session. The next Start/tap creates a fresh UUID. Signing out
  also finishes a paused session; pause capture first to change accounts.
- A successful explicit sign-in starts a fresh session on the next Start, even
  for the same surfer. Failed sign-in preserves the previous account/session.
  The popup stays open with an error and permits retry; while connecting its
  controls and dismissal are disabled. A verified connection displays confirmation.
- SDK taps immediately following another tap/swipe are debounced using the
  [configured interval](../Parameters/README.md).
- Android Back retains its PU confirmation dialog; its buttons or timeout
  confirm/cancel. A side tap pauses capture and cancels that dialog.

The mapping uses Sport SDK 2.6.2 `Screen.onTouch(TouchDirection)` and enables touch
only. See the vendor [samples](https://github.com/everysight-maverick/samples/tree/main/android)
and [display capabilities](https://everysight.github.io/maverick_docs/sdk-engine/display/).
The HUD uses a 640×400 `FullScreen`, configurable native vector colors and stock small text,
fixed numeric cells and a lower metrics layout. The top-right session icon is a
gray hollow circle with no open session, a red dot after durable recording starts
or resumes, and amber pause bars after accepted callbacks drain. The paused icon
remains during its final end write; the gray circle appears after it commits.
The glasses HUD omits READY, Start Session, PAUSED and Resume recording labels.
PU controls and accessibility descriptions still name the state/actions; disk
errors and saving feedback remain visible. A storage failure turns recording
off and shows a PU error / CHECK PI.
Pure in-memory HUD previews never show a recording dot.
The blank page keeps the dot, battery and source-status icons and remains in the active session; a swipe
returns to HR. Simulation banners, page counters and angle-unit labels are omitted.
COG and speed are spaced farther apart. HR has a vector heart. Heel/trim keep short labels and
show unsigned magnitudes with native vector direction arrows. Negative heel
points diagonally left/down; positive heel points diagonally right/down.
Negative trim points down; positive trim points up. A displayed zero or missing
value has no direction arrow. Live Atlas signed values use these same arrows.
Unavailable, non-finite and out-of-range
values show `--`. Speed reserves two digits before the decimal (`99.9` maximum).
Formatting limits are 999 bpm, 99.9 speed units and ±180.0
degrees; these are UI bounds, not validated sensor ranges.

Live navigation skips pages whose sensor is unavailable: HR requires the band,
and all Atlas metrics pages require fresh Atlas data. If the current page loses
its source, the controller moves to an available metrics page; if neither source
is available, it shows Blank with the crossed-out status icons. The initial
waiting Blank opens the first available metrics page when readings arrive.
A deliberately selected Blank remains blank. Recovered sources rejoin the cycle.
Mock mode retains all pages so missing-value fixtures remain inspectable.

Each metrics page names its required source in the PU session summary: HR needs the HR band; course/speed, speed/heel/trim and
Course–Heading Offset need Atlas. Blank requires neither. Both source icons
remain beside the battery on the start/paused screen, every active page and end confirmation: a
heart for HR, a satellite for Atlas. A red X crosses only an unavailable source.
HR availability needs a fresh nonzero reading without reported contact loss;
Atlas availability needs a fresh valid packet and does not imply a GNSS fix.
Missing/unassigned/stale HR never suppresses Atlas fields, and missing Atlas
never suppresses BPM. In mock mode, these indicators describe the synthetic
fixture rather than physical connections.

A Wi-Fi icon appears to the left of the sensor icons on all these screens,
using the same light-gray available and muted-gray unavailable colors.
It is uncrossed only when Android's default network uses Wi-Fi and reports
validated internet access. No Wi-Fi, captive portals and unconfirmed internet
all show the same red diagonal slash, matching the unavailable sensor marks.
This indicates Wi-Fi internet readiness;
surfer sign-in and successful backend upload remain separate in the PU sync
status. Network changes never start, pause or end a recording, and offline
recording remains available. The existing glasses battery colors also remain
visible before Start and while paused; no sensor battery field is inferred.

The **Course–Heading Offset** page places COG and HDG side by side above the
large absolute difference (one decimal degree) and a horizontal direction arrow.
It calculates `delta = ((COG - HDG + 540) % 360) - 180` from unrounded valid
bearings, displays `abs(delta)`, and points right for positive / left for negative.
At exactly zero or 180 degrees there is no arrow. For example HDG 355, COG 5
shows 10.0 degrees right; the reverse shows 10.0 left. Missing, nonfinite or
out-of-range bearings produce `--` and no arrow; one available bearing can still
be shown independently. Both live bearings come from the same Atlas packet and
share its stale deadline.

HDG uses the native Atlas heading field without reference or mounting correction.
Its true/magnetic reference and agreement with COG's reference remain unconfirmed;
the page is not a calibrated leeway estimate. Field evidence remains in the
[protocol reference](../sensor_understanding/vakaros_atlas/README.md#main-live-packet-layout).
Sailing simulation varies signed offsets through both sides and zero; Wide gives
exactly 180 degrees and Missing gives unavailable bearings/source indicators.

The **Mock data** switch and **Sailing / Wide / Missing values** selector are
simulator controls. Choose the input mode before starting; mode changes are
blocked during recording. Synthetic ticks enter an explicit fixture boundary and
are saved with a reserved local synthetic owner and provenance, separate from
live data. They are not real measurements or eligible for real uploads. Missing
synthetic values produce gaps rather than invented zeros. Session/input
generations reject callbacks from earlier recordings; stopping rejects new
samples and finishes already queued writes. The dot reflects local recording,
independently of Wi-Fi and sensor/glasses connection status.
Beside it, a small battery icon fills in proportion to the glasses' reported
percentage. It is green above 35%, orange at 35% or below, and red at 20% or
below. At 10% or below while unplugged, a tiny steady plug symbol requests
charging. There is no flashing, popup or percentage label. Unknown/disconnected
battery status uses a gray outline with a dash, never a fabricated zero.
SDK battery/charger callbacks and the initial READY status update the same frame
for glasses and PU; mock metric updates never replace this device status.
Sailing mock angles periodically become positive and negative so arrows visibly change.
UI state survives Activity recreation in memory; process death/relaunch starts
ready. Gesture hints and session explanations are kept out of the display; use
this guide for controls. Synthetic updates pause while the Activity is not
foregrounded; live reception and freshness continue in the service. Public parameters,
units and defaults are owned by [Parameters](../Parameters/README.md).

## Local recording and pending uploads

`RecordingWorker` serializes disk operations off the UI thread. `RecordingStore`
saves sessions and immutable payloads/upload intents in one private Android
SQLite database (`aerovision-recordings.db`) using transactions, foreign keys and
FULL synchronous commits. Original HR and Atlas notifications are recorded once;
the HUD's periodic refresh does not generate duplicate sensor samples. Raw Atlas
angles, zero speed, null fields, contact flags and RR intervals remain intact.
The motion wire shape is supported by the store, but no motion acquisition hook
is added in 9C. No readings are fabricated for an unavailable source.

Each sample gets its UUID once on capture. Reception UTC is anchored at session
start and advanced with Android elapsed-realtime nanoseconds, preserving order
across wall-clock changes. Start uses calibrated application UTC when available,
or the Pi's date marked **Time unverified**. Recording is not blocked by Wi-Fi
or missing calibration, including after reboot. The PU shows clock readiness
and the active session's time warning separately from upload status. Calibration
is restored after an app restart only within the same boot/backend.
Mock input is independent. The
[clock contract](../contracts/controller-integration.md#application-clock-calibration)
owns cache, refresh, timestamp preservation and TLS/OS-date limitations.
The current BLE adapter supplies millisecond elapsed reception times; this is
not sensor observation timing. Reference/sign conventions and real device timing
still need teammate verification.
Queue rows retain owner, input mode and exact payload through restart. The 9D
uploader clears only fully acknowledged operations, in one local transaction.
Losing Wi-Fi does not end or pause recording;
upload synchronization is described below.

With local synchronization configured, sign in to a verified surfer account
created through the emulator dashboard. Its server-mapped application UUID owns
new live recordings and remains cached for offline recording. The
[controller contract](../contracts/controller-integration.md#local-recording-lifecycle)
owns pause/resume, account changes and final-end behavior; queued records keep
their original owner. `-PrecordingOwnerId=SURFER_APPLICATION_UUID` remains an optional
public owner fallback, not authentication or upload authority. A configured
backend is needed for calibration/upload, not for local capture.
Without a signed-in or explicitly configured owner, live Start reports an error
and records nothing. Mock recordings retain their separate synthetic identity
and are never selected for upload.

Storage/session/sample budgets, queue bounds and reserved disk space are owned by
[Parameters](../Parameters/README.md). Capacity/write/queue failures stop capture
with an explicit error while retaining earlier data. The worker attempts to save
a `storage_error` end using reserved capacity; if the actual disk cannot commit,
the open journal remains for recovery on the next launch. Do not clear app data or
uninstall the app when pending recordings must be retained. No service key or
private telemetry is placed in Git or Android backup.

## Emulator synchronization

Rebuild/install the **debug** app with `-PcontrollerHost=10.0.2.2` for an Android
emulator, or the development Mac's canonical Wi-Fi IPv4 address for the Pi.
Campus Wi-Fi may use public-range addresses. Start the restricted
[direct Wi-Fi gateway](../cloud/README.md#direct-wi-fi-to-local-emulators)
for a physical Pi; it requires no ADB forwarding or ongoing debugging connection.
`localhost`/`127.0.0.1` remain an optional ADB reverse shortcut. Start the
[Firebase Emulators](../cloud/README.md#run-locally) on that development machine.
Auth/Functions must be reachable at their configured local ports through the
gateway, while the emulators themselves remain bound to loopback.
The default emulator host is empty (emulator sync disabled), and release builds
never enable HTTP emulator sync. Online builds use the separately configured HTTPS endpoints.
Only the two demo project paths and explicitly configured localhost/unicast IPv4
hosts are accepted. Cleartext
networking is enabled only by the debug manifest for these local emulators.
Production still requires the separate device-authentication/deployment review.

Use **Sign in surfer**, then record normally. The worker verifies email/role and
the backend owner mapping before caching the account. Passwords are not retained;
ID/refresh tokens use private [Android Keystore](https://developer.android.com/privacy-and-security/keystore)
AES-GCM storage scoped to the configured endpoint. Refresh uses the
[Firebase Auth REST API](https://firebase.google.com/docs/reference/rest/auth)
and revalidates the same surfer. No admin key is used. A lost/unreadable credential
requires sign-in again, while queued recording data stays intact. Sign out stops
that identity's uploads without clearing its queue. Switching surfers uploads
only the newly signed-in surfer's records.

`RecordingUploads` persists each immutable request body and its ordered record
membership before the first HTTP attempt. Single-stream batches respect both the
record count and byte limits. Start is acknowledged before samples; buffered
samples remain valid after a stopped session. HTTP runs on a separate serial
worker without holding recording locks. Every successful response must match the
request's session/operation or batch/stream and acknowledge exactly all submitted
IDs, without omission, overlap or duplicates. Malformed responses retain the
original request for retry. Timeout/lost responses retry unchanged IDs and bodies.

After a valid server receipt, one SQLite transaction consumes those outbox rows,
releases their sample budget and discards the request. Fully synchronized ended
session metadata is also removed; open capture metadata stays until final End. There
is no deletion before valid acknowledgment, and local acknowledgment rollback
keeps the original intent. The backend retains its immutable retry receipts.
This is the default local retention policy: pending data is retained until sync;
acknowledged history is available through the dashboard.

Network availability wakes the worker; a periodic fallback drains bounded passes.
Android JobScheduler also persists a network-constrained job so pending data can
resume after process restart/reboot. Android can defer jobs; physical reconnect,
background timing and power behavior require later device verification. Network
errors/5xx/429 use bounded exponential backoff with jitter. Retry-After deadlines
are persisted and survive restarts/network changes. Revoked/forbidden credentials
hold that owner's uploads for sign-in. Conflicting/invalid requests hold their
session while other sessions can continue. **Retry held uploads** explicitly
retries unchanged data for the signed-in owner after review; it does not edit or
delete samples. The PU shows account, synchronization state and pending count in
reserved space. Capture errors remain separate from network/authentication status.

## Verification

The phone equipment checkpoint adds three independent source selectors and an
application-owned glasses SDK. Its local/native results, published UI review and
remaining hardware limits are recorded in the
[equipment contract](../contracts/phone-equipment.md#verification).

The BLE Wi-Fi provisioning prototype includes the command engine, Android GATT
service and Chrome browser controls. Authenticated Android pairing is enabled
only in the explicitly selected debug test build. Bounded Pi/Android Chrome
discovery, protected Wi-Fi scanning and reconnect checks passed on 2026-12-27;
the managed Pi Wi-Fi controls now support new and saved personal networks.
The user confirmed joining a personal network and recovering from Pi Wi-Fi off
using saved settings from the phone. Production headless authorization remains pending.
Its evidence, limits and test procedure are owned by the
[Wi-Fi provisioning contract](../contracts/wifi-provisioning.md).

Paused-swipe final end and the three session-state icons were checked on the
Raspberry Pi 4, Android 14/API 34, on 2026-12-27. Three native tests passed:
two `HudReadyUiTest` cases and `PausedSwipeRecordingTest`. The ring-color test
initially sampled an anti-aliased edge; sampling inside the same stroke corrected
that assertion without changing the renderer. The gesture test uses injected
SDK events and synthetic samples in isolated native SQLite; it never uploads
them. That debug build and 104 JVM tests also passed, with one opt-in
emulator integration test skipped.

Separately, the wearer physically tapped Start, paused (amber bars), resumed
(red dot), then paused and swiped to end (gray hollow circle). Native UI and
SQLite readback confirmed active/paused/ended states, identical UUID/start time
across Resume, a durable `user_stop` end, and a different UUID on a new start.
The first attempt included additional user gestures, clarified before repeating
the staged sequence; it was not a spontaneous end. HR/Atlas had no fresh samples,
so this verifies controls and wearer-reported icons, not sensor data or optical
latency. Application time calibration was unavailable, and these test sessions
retained their original Pi dates marked `device_unverified`; no clock change or
timestamp rewrite was made. Existing queued data and five account/sensor
preference files matched the baseline at final readback. During the restart
checks one saved sign-in was found cleared; after the user said logout was
unintended, its original encrypted file was restored on the same Pi and the
account loaded successfully. The logout's cause was not established. Upload
status remained offline, so this check does not verify live cloud upload.
Recording was left stopped. Private evidence
is in `local_data/phone-setup/pi-20261227/EXPERIMENT.md`; the original local-build
plan remains in `local_data/session-ui/paused-swipe/EXPERIMENT.md`.

The pre-recording status bar and Wi-Fi icon passed debug/release builds,
86 JVM tests (one opt-in emulator integration test skipped) and one Pi native
UI test on Android API 34. The native test used synthetic display fixtures,
checked matching PU/SDK cached frames and Wi-Fi pixels, and never started a
recording. A normal idle run reported validated Wi-Fi, while the selected HR
and Atlas did not provide fresh measurements. Before/after backups both held
zero recordings/outbox entries, with saved accounts and sensor selections
unchanged. Physical Wi-Fi loss and wearer-visible HUD acceptance remain pending.
Local evidence is in `local_data/session-ui/display-status/EXPERIMENT.md`.

The offline-start correction passed **82 JVM tests** (one opt-in emulator test
skipped), **93 backend emulator tests**, **123 Flutter tests**, Flutter analysis,
debug/release/test APK builds and the production web build. **Three native tests
passed on the Pi**: an injected offline-boot recording in isolated native SQLite,
actual HTTPS calibration, and cache boot/source checks. The offline simulation
started without calibration, kept one UUID through pause/resume, and saved
samples/end using the original Pi date marked `device_unverified`. No test data
was uploaded or added to the normal queue. The app's real existing database
gained the nullable time-quality column; pending count remained zero and account
and sensor-selection settings were byte-identical. The API/dashboard and tested
APK are deployed/installed. This supersedes the prior requirement to wait for
Wi-Fi before live Start. Physical Wi-Fi loss/power-cycle tests remain user review
checks; private evidence is under ignored `local_data/firebase/offline-recording-*`.

The automatic application-clock phase passed **79 JVM tests** (one opt-in
emulator integration skipped), **92 backend emulator tests**, debug/release
APK builds and Android test APK compilation. **Four native tests passed on the
Pi**: actual HTTPS calibration, isolated cache boot/source checks, and two
synthetic sign-in dialog checks. The observed app-minus-backend time difference
was **+248 ms** while Android system time remained **2,818,662 ms behind**.
This is one network comparison, not a precision guarantee. No manual system-clock
correction or ADB forwarding was used; ADB installed and observed the tests.
The API endpoint is deployed in the existing online project and the tested APK
is installed. Post-test queue count remained zero, with identical saved-account
and sensor-selection settings. Private evidence is under ignored
`local_data/firebase/network-clock-*`. Physical reboot/Wi-Fi loss, long offline
drift and sensor timing remain outside this focused check.

The sign-in/session-controls update passed **72 JVM tests** (one opt-in emulator
test skipped), debug/release APK builds and Android test APK compilation.
**Three focused native UI tests passed on the Raspberry Pi 4, Android API 34**:
popup validation/mismatch/retry/success, pending-dialog lifecycle, and
start → pause → resume with the same UUID → confirmed End. Authentication
outcomes and SDK touch callbacks were synthetic; no real surfer password or
wearer gesture was used. Exact before/after SQLite comparison preserved all
**345 existing pending records**, with two additional synthetic session intents
and no open session after cleanup. Physical pause/resume gestures and a real
sign-in remain review checks. This supersedes the earlier tap-to-final-end
behavior in the historical checks below. Private evidence is under ignored
`local_data/firebase/session-controls-*`.

Checkpoint 9D passed **64 local JVM tests**, debug/release APK builds and
compilation of the Android test APK. Lint reported **0 errors and 33 warnings**
(platform/UI/style/dependency notices). The
JVM suite uses on-disk SQLite through a test-only
[SQLite JDBC driver](https://github.com/xerial/sqlite-jdbc/releases/tag/3.51.3.0);
Android ships its native SQLite API, with no JDBC dependency. Tests cover atomic
recording/outbox writes and rollback, reopen/recovery, retained UUIDs/payloads,
raw/null/zero fields, owner/input isolation, timestamp ordering, capacity and
reserved space, queue overload, storage failures, OFF/stale callback rejection,
commit-driven indicator state, tap/swipe behavior and wall-clock changes.
Five Kotlin-generated start/end/HR/Atlas/motion payloads in ignored
`build/reports/recording-contract.json` also passed the shared JSON schemas.

Sync tests additionally cover lost responses, durable request bodies, malformed
receipts, acknowledgment rollback, payload splitting, account/synthetic isolation,
refresh and reauthorization, persistent Retry-After, held-session recovery,
header-only auth, redirect refusal, bounded responses and capture during HTTP.

With `JAVA_HOME`, `ANDROID_HOME` and `GRADLE_USER_HOME` set as in Build and run,
run from the repository root:

```sh
npm --prefix cloud run test:controller
```

This opt-in Kotlin/Firebase integration test passed against the isolated
`demo-aerovision-test` Auth/Functions/Firestore stack. It uses disposable synthetic
accounts and a temporary SQLite queue, tests actual sign-in/refresh, offline
capture/Stop, uploads after server end, response loss after real server commit,
queue reopen, full history readback and account switching. It resets only the
test project's data, and never logs tokens/passwords. The normal JVM suite skips
this one test unless invoked by that guarded harness. Full backend regression
and shared contract checks are documented in their component guides.

### Initial hardware review — 2026-12-15

Tested checkpoint `814be14` with the appearance-fixture correction and wearer
test in this checkpoint on Raspberry Pi 4, Android 14/API 34, arm64-v8a
(build `AP1A.240405.002.B1`), using Maverick Sport SDK 2.6.2. The installed app's
data was archived privately before updating both APKs in place. The Pi clock was
six days behind; it was aligned to the Mac before live acquisition, with an
immediate whole-second difference of zero. No latency measurement is claimed.

- Native SQLite reopen/recovery and Keystore token round-trip: **2 tests passed**,
  using isolated synthetic namespaces.
- Software UI checks: **6 of 7 initially passed**. The appearance fixture lacked
  an explicit synthetic recording ID required by the commit-driven indicator.
  After correcting that debug fixture, its rerun and both physical glasses SDK
  checks passed (**3 tests**): readiness, brightness, battery and all HUD pages.
  These checks use synthetic measurements and injected touch callbacks.
- `GlassesGestureTest`: **1 test passed**, using wearer-delivered tap → swipe →
  tap without injected callbacks. The test observed durable Start, the SDK's
  recording dot, a changed page with unchanged recording ID/start time, durable
  Stop and removal of the dot. Measurements were synthetic. The first attempt
  failed after additional taps; the wearer confirmed multiple taps before the
  controlled rerun. This does not establish optical readability or all debounce
  edge cases.
- `LiveIntegrationTest` with `sourceIsolation=only`: **1 test passed** with real
  Garmin HRM, Atlas and Maverick connected. Both feeds reached all five native
  SDK pages; deselecting each sensor left the other live, and both recovered.
  Recording ended locally. No real sensor samples were uploaded.

The wearer check is opt-in after installing the debug and test APKs:

```sh
adb -s DEVICE shell am instrument -w -r -e wearerGestures true \
  -e class org.aerovision.hub.GlassesGestureTest \
  org.aerovision.hub.test/androidx.test.runner.AndroidJUnitRunner
```

At `WEARER_STEP: TAP_START`, tap once, pause three seconds, swipe once, pause
three seconds, then tap once to stop. The test waits up to two minutes per stage.
Synthetic recordings stay local and cannot upload. The emulator-only
[review identity helper](../cloud/README.md#hardware-review-identity) generates
no measurements. Local raw diagnostics and recordings remain ignored by Git.

Android logs showed Wi-Fi network changes automatically disabling wireless ADB;
no command to disable wireless debugging was sent. Actual Wi-Fi loss and power
interruption need a reliable recovery/control path before testing. Native
background scheduling, full Activity/service lifecycle, local/cloud identifier
and count reconciliation, four-surfer load, sustained storage throughput and
optical agreement remain pending. These bounded checks do not supersede older
recorded hardware failures below.

Following the user's request for a live web preview, the Pi was observed signed
in as the existing local Noa fixture account. That identity was retained while
recording; earlier hardware-review-owner recordings remain queued for their own
account. A new physical-tap-started recording, **LIVE Pi — hardware review**,
reached the local demo backend. The coach's session list and live snapshot both
returned HTTP 200; successive snapshots showed fresh HR and Atlas streams with
advancing sample IDs. The account display name remains **Synthetic Noa**, but
these measurements are real sensor input. Motion has no live acquisition hookup.
The preview is at `http://127.0.0.1:5050/?screen=live` using the local coach
credentials in the [review guide](../cloud/README.md#synthetic-review-data).
Select this session and open the live view. Tap the glasses once to stop when
finished. This verifies Pi upload and authorized live API readback, not browser
rendering, complete local/cloud reconciliation or interruption recovery.

### Direct Wi-Fi review — 2026-12-15

Rebuilt the debug app with the Mac's Wi-Fi IPv4 address and updated it in place
after Stop. No data was cleared. The restricted development gateway served the
app's existing Auth/Functions ports while every Firebase Emulator stayed on
loopback. Campus addresses are public-range, so debug host validation now allows
explicit canonical unicast IPv4 addresses; production routes remain excluded.
The build and **65 JVM tests passed** (one opt-in emulator test skipped), plus
**4 gateway tests** covering request/auth preservation, peer isolation, blocked
administration/signup/non-controller routes and payload bounds.

Removed all ADB port forwards, signed in as the same local Noa fixture account,
then disconnected the ADB device transport completely. With `adb devices` empty,
the wearer started a new recording. Successive authorized coach snapshots showed
fresh HR and Atlas with advancing sample IDs in the same session. This recording
is named **LIVE Pi — direct Wi-Fi**; the test account's display name remains
**Synthetic Noa**, while its measurements are real.

Stopped only the Wi-Fi gateway for approximately 30 seconds; the session stayed
open and dashboard readings became stale. Restored it without reconnecting ADB.
After retry/backlog catch-up, both streams became fresh in the same session.
Readback of an interior outage window contained **71 Atlas and 25 HR samples**,
each with a unique ID. Private backend receipts confirmed every one was accepted
after the restoration request. This checks upload-endpoint interruption and
buffered delivery, not physical Wi-Fi loss, power loss, exhaustive local/cloud
count reconciliation or a guaranteed recovery time. ADB remained disconnected
through the final checks. The Mac is still required to host these development
emulators; the future deployed HTTPS backend removes that dependency.
The review data was exported to ignored `local_data/emulator-review-wifi/`;
this is a snapshot, while ongoing recordings continue updating the running emulator.


On 2026-12-08, live navigation was changed to skip unavailable sources and
automatically leave an unavailable metrics page. All 38 unit tests passed.
Session UI checks passed across the corrected fixture runs, including the
source-loss/return navigation and synthetic course/heading scenarios. Mock
mode intentionally retains every page for missing-value previewing.

The five-page/source-status extension passed 36 unit tests, seven Pi software UI
tests, debug/release builds and lint (zero errors, 27 warnings) on 2026-12-07.
Synthetic screenshots cover wraparound in both directions, zero, exactly 180,
missing bearings and each missing-source icon. A targeted recheck verified the
corrected Course–Heading Offset label spacing in the PU preview.

The focused `sourceIsolation=only` physical check passed: all five native SDK
pages rendered live readings, Atlas remained fresh for six seconds with HR
unassigned, HR remained fresh for six seconds with Atlas unassigned, both sources
reconnected after selection and ending cleared the session. These checks used
live data; the field reference/calibration limitation above still applies.

The first extended live run rendered all five pages but **failed** its later
recreation/background check: Atlas stopped delivering valid notifications while
HR continued for roughly 50 seconds afterward. Atlas reconnect/activation did
not restore streaming within that run. This failure is retained and unresolved;
the focused source-isolation pass does not establish background recovery.
Evidence, failed attempts and source fingerprints are local under ignored
`local_data/course-heading-20261207/`. The earlier integration baseline follows.

On 2026-12-07, debug/release builds, 30 production unit tests and six Pi software
UI tests passed; lint reported zero errors and 26 warnings. Three opt-in hardware
tests were skipped in that software run and the live test ran separately.

Live integration verification on 2026-12-07 passed the opt-in three-device test
on the Android 14/API 34 Pi: concurrent real HR/Atlas fields on all four native
SDK pages, Activity recreation, six seconds in the background, mock/live
isolation, Bluetooth off/on recovery and end cleanup. The user restarted the
glasses after the initial scan could not find them; that initial attempt is
retained as a failed check. The sensor-only lifecycle check also passed.

**Android Bluetooth process aborts** occurred during mock-to-live reconnection
in both full-device runs
before the deliberate Bluetooth-off tests: the native HCI layer asserted while
waiting for `LE_SET_SCAN_ENABLE` and receiving `LE_CREATE_CONNECTION_CANCEL`.
Android restarted Bluetooth; the hub automatically reconnected all three links
in each run. The final renderer build also passed the full live test, including
verification that each page reached the native widget tree and visual review of
the live preview captures.
The cause is not diagnosed and this run does not establish platform reliability
or on-water readiness. No hub-process crash was observed. Optical agreement,
wearer gestures with live data, sustained load and independent single-source
physical loss remain untested in this run. The local evidence and failed attempts
are retained in ignored `local_data/main-integration-20261207/`.

The live integration suite is separate from the historical synthetic-display
checks below. It requires the actual three devices and explicit addresses:

```sh
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=org.aerovision.hub.LiveIntegrationTest \
  -Pandroid.testInstrumentationRunnerArguments.live=true \
  -Pandroid.testInstrumentationRunnerArguments.hrAddress=AA:BB:CC:DD:EE:FF \
  -Pandroid.testInstrumentationRunnerArguments.atlasAddress=11:22:33:44:55:66
```

It checks real fields on all HUD pages, Activity recreation, background
reception, mock/live isolation, reconnect and end cleanup. Add `-Pandroid.testInstrumentationRunnerArguments.sourceIsolation=true` to
deselect each source in turn and verify the other remains fresh for six seconds.
Use `sourceIsolation=only` for the five-page/source-isolation check without the
separate recreation/background and mock/live recovery phases.
Add
`-Pandroid.testInstrumentationRunnerArguments.bluetoothRecovery=true` to briefly
disable Pi Bluetooth, check unavailable values and restore all links. This
interrupts other Bluetooth connections too. Add `-Pandroid.testInstrumentationRunnerArguments.glasses=false`
for a sensor-only lifecycle check; it makes no physical-glasses claim. Preview/SDK checks do not provide
optical readback. Independent source freshness and packet decoding are covered
with synthetic production unit tests.

Amber/battery verification on 2026-12-07 passed 23 unit tests, six Pi software UI
tests and the opt-in `GlassesSessionTest#configuredAppearanceAndLiveBatteryReachNativeDisplay`.
Debug/release builds passed; lint reported zero errors and 15 warnings. The live
SDK reported brightness 200, battery 93%, charger disconnected, with a created
640×400 native screen and matching shared frame. Threshold colors, proportional
fill, unknown status and the low-battery plug were checked with synthetic battery
fixtures, without draining the glasses. Optical comfort remains a wearer judgment.
The ignored evidence record is `local_data/session-ui/amber-battery-20261207/EXPERIMENT.md`.

### Color and brightness comparison (debug only)

The current UI baseline is committed as `c3d425e`. The separate appearance fixture
uses the same HUD renderer with bolder numeric strokes, frozen mock values and
eight color/brightness pairs. It does not select a permanent session theme.
Launch it alone from a debug build:

```sh
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon installDebug
adb shell am start -S -n org.aerovision.hub/.HudAppearanceActivity
```

`-S` closes any existing app session before opening the comparison. Normal
sessions use the configured appearance from [Parameters](../Parameters/README.md);
comparison presets remain temporary. Numbers use heavier vector strokes in both views.

| Preset | Color | Raw glasses brightness |
| --- | --- | --- |
| 1 | Green reference | Reported pre-test level, or 128 if unavailable |
| 2 | Green | 64 (32 if the reference is already 64) |
| 3 | White | 64 |
| 4 | White | 112 |
| 5 | Warm white | 80 |
| 6 | Cyan | 64 |
| 7 | Cyan | 112 |
| 8 | Amber | 80 |

The PU shows the preset number, color and raw brightness on the SDK's 1–255 scale;
these values are not perceptual percentages. Swipe forward/back or use
**Previous preset / Next preset** to compare manually. **Start 12s cycle** advances
through the remaining presets and stops at preset 8; **Pause cycle** or a manual
selection holds the current choice. No HUD metrics pages change during this test.
The red session-reference dot stays red. The PU preview shows color; evaluate the
brightness and comfort through the actual glasses. **Close comparison** or Back
restores the reported pre-test brightness when still connected. A forced process
termination cannot guarantee restoration. No choice is saved automatically.

The fixture lives in `tests/appearance/`, mapped only into the debug source set.
It is absent from release builds. Its software UI test disables auto-connection,
checks all eight offline preview colors and the unchanged red dot/page, and captures
selected preview frames. The original automatic page-cycling integration test is
a separate opt-in test; it does not run inside the normal app or this fixture.

### Automated checks

```sh
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon testDebugUnitTest connectedDebugAndroidTest
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon \
  -PspeedUnit=knots -PsimulatorEnabled=false testDebugUnitTest connectedDebugAndroidTest
```

Unit tests cover swipe page order/wrap, inactive page taps, unchanged session state, end guards/timeout,
both unit conversions, unavailable/invalid/zero values, late mock ticks and
stroke bounds for sailing/wide/missing scenarios, attitude magnitudes and arrow
directions. Pi instrumentation exercises
actual PU listeners, injects SDK touch enums through the production screen,
checks native stock-font coverage/bounds and recreates the Activity. Injected
events do not establish which events a physical slider emits.
Software UI tests disable automatic glasses and sensor connection through internal
launch extras. The older real-display fixture enables glasses alone, then disables physical
touch during scripted callbacks and timed screenshots so wearer input cannot
alter its fixtures. The regular app always enables touch after authentication.

Instrumentation retains test screenshots (synthetic or live according to the fixture) in
`/data/local/tmp/aerovision-session-ui/` on the Pi after test-app uninstall.
Retrieve with `adb pull` for visual review. Reports live under `build/reports/`;
keep generated evidence outside Git.

Both this application and the separate `Unit Tests/maverick` Gradle project enable
`org.gradle.configuration-cache=true` in their own `gradle.properties`. Repeated
builds were verified to report **Configuration cache entry reused**.

The physical-display test is separate and opt-in:

```sh
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=org.aerovision.hub.GlassesSessionTest \
  -Pandroid.testInstrumentationRunnerArguments.glasses=true
```

It requires one discoverable Maverick, authenticates, displays synthetic wide
and missing pages, injects SDK touch events and checks continued readiness.
Optical agreement, physical gesture delivery and readability while moving
require someone wearing the glasses. No optical readback or latency is measured.

Observed on 2026-12-01 after the lower four-page HUD revision: 17 unit tests passed
and the Android 14/API 34 Raspberry Pi passed all five instrumentation tests,
including the opt-in physical-glasses test. Automatic discovery/authentication,
640×400 native SDK pages, simulated and unavailable values, wraparound and ending
were exercised with the glasses connected. SDK preview screenshots showed the
updated lower layout, red active-session dot, dot-only blank page, wider COG/speed
gap, two-digit speed and unsigned attitude values. Simulation banners, page counts
and angle-unit captions are absent. The timed live check observed both directions
for heel and trim as mock values crossed zero. SDK forward/backward callbacks advance one page;
active-session tap callbacks preserve the page. Unit conversion tests
cover both speed units; both build configurations also passed the earlier UI suite.
Android lint passed with zero errors
and seven warnings (platform attributes/widgets, backup configuration, launcher
icon, English strings and a Canvas KTX suggestion). The earlier unavailable
glasses/Pi connection was restored for this run. The physical test is skipped
unless explicitly enabled. The wearer previously confirmed physical display
visibility. The revised physical swipe behavior and arrow readability still need
wearer confirmation. Local reports, screenshots and source fingerprints
are under the ignored `local_data/session-ui/` directory.

### Phone-assigned surfer accounts

The [account contract](../contracts/controller-accounts.md) describes Keystore identity, encrypted scoped grants and SQLite recording bindings. Configure public `HUB_SIGNING_PUBLIC_KEY` with the Firebase build configuration; keep the backend private key out of APKs. The account checkpoint was installed on December28; [current-surfer acceptance](../contracts/controller-accounts.md#installed-current-surfer-acceptance-2026-12-28) records verified phone assignment/recording and remaining physical tests.

### Physical button and status pixels

The [physical controls contract](../contracts/physical-controls.md) owns the tested button/LED logic, configuration and next bench checklist. The button-only sysfs driver and foreground service are implemented behind `-PphysicalButtonEnabled=true`, with per-pin emteria provisioning required. Pixel output remains disabled. An opt-in debug JNI probe now compiles upstream rpi_ws281x for Android and inspects read-only hardware metadata; see the contract for build and inspection commands.
