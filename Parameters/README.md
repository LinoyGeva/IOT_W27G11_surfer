# Parameter catalog

Build configuration is passed as Gradle project properties to
`raspberry_pi_hub/gradlew` (for example `-PspeedUnit=knots`). Changes require rebuild
and reinstall. Sensor addresses are selected on the phone or PU and saved locally without
a rebuild. No general settings screen is implemented. `HudAppearanceConfig`
also accepts color and brightness together for the future settings UI.

| Parameter | Default | Accepted values / behavior | Source |
| --- | --- | --- | --- |
| `simulatorEnabled` | `false` | `true`, `false`; live sensors by default. The PU **Mock data** switch overrides it in memory; enabled means synthetic metrics on both displays and stops sensor acquisition. No simulation banner is rendered. | `raspberry_pi_hub/build.gradle.kts` → `BuildConfig.SIMULATOR_ENABLED` |
| `pairedWifiSetup` | `false` | `true` enables authenticated Android pairing for the approved debug-only phone setup prototype. Release builds always disable these controls. This is not production headless authorization or surfer enrollment; see the [provisioning contract](../contracts/wifi-provisioning.md). | `raspberry_pi_hub/build.gradle.kts` → `BuildConfig.PAIRED_WIFI_SETUP` |
| `managedWifiSetup` | `false` | Opt-in debug-only removable device-admin receiver/test APK; requires `pairedWifiSetup=true` and install with `-t`. Building/installing does not assign Android ownership. Explicit `dpm` provisioning is separate and may be blocked by existing accounts. Release always disables the receiver/test-only flag. | `build.gradle.kts` → `BuildConfig.MANAGED_WIFI_SETUP`, manifest placeholders |
| `speedUnit` | `km/h` | `km/h` or `knots`, displayed as `km/h` or `kts`. One internal speed in m/s; multiply by 3.6 or 3600/1852 for display. | `raspberry_pi_hub/build.gradle.kts` → `BuildConfig.SPEED_UNIT`; `main/SessionController.kt` |
| `recordingOwnerId` | Empty | Temporary public lowercase surfer application UUID for local live recording. Fallback for capture-only builds; signed-in surfer mapping takes precedence. Empty blocks live Start if no cached signed-in owner exists. Not an authentication token. | `build.gradle.kts` → `BuildConfig.RECORDING_OWNER_ID` |
| `controllerHost` | Empty | Debug-only Firebase Emulator host: localhost or an explicitly configured canonical unicast IPv4 address. For direct Wi-Fi, use the Mac's Wi-Fi address with the restricted gateway. Empty disables emulator sync; release builds never use HTTP emulators. | `build.gradle.kts` → `BuildConfig.CONTROLLER_HOST` |
| `firebaseConfig` | Unset | Path to ignored public client JSON with `USE_FIREBASE_EMULATORS=false`, `FIREBASE_PROJECT_ID`, `FIREBASE_API_KEY`. Selects pinned project HTTPS endpoints in debug/release; cannot be combined with `controllerHost`. Never use a service-account file. | `build.gradle.kts`; `main/ControllerHttp.kt` |
| Clock calibration | Startup / network return / 30 min | One app-scoped clock, boot/backend-scoped calibration cache. Offline Start is allowed without calibration using Pi time marked unverified. Session time/provenance remain fixed through upload and retries. | `main/ControllerClock.kt`; controller contract |
| Clock request bounds | 3 s connect/read / 5 s round trip | Reject slow, malformed or mismatched nonce/version/UTC replies. Midpoint estimate includes network uncertainty; no claim of measured clock accuracy. | `main/ControllerClock.kt`; `main/ControllerHttp.kt` |
| Clock retry | 2–60 s | Monotonic exponential backoff; reconnect coalesced with a 2 s minimum between attempts. Retain valid calibration during outage. | `main/ControllerClock.kt` |
| Sync pass / poll | 4 operations / 2 s | One serial network worker; network events wake it. Persistent Android jobs provide background recovery subject to OS scheduling. | `main/ControllerSync.kt`; `ControllerSyncJob.kt` |
| Upload batch | 50 records / 128 KiB | One stream per immutable persisted request; split at either bound. | `main/RecordingUploads.kt`; controller contract |
| Network request limits | 10 s connect/read / 256 KiB response | Bounded HTTP requests; redirects are not followed and tokens stay in headers. | `main/ControllerHttp.kt` |
| Sync retry | 0.75–60 s | Backoff starts at a 1 s base and doubles, with jitter 0.75–1.25 and a 60 s cap. Server Retry-After (up to 24 hours) is persisted and takes precedence. | `main/ControllerSync.kt`; `ControllerHttp.kt` |
| Tap debounce | 350 ms | Ignore a tap arriving within this interval after a tap/swipe; long tap never controls recording. Physical SDK delivery still requires testing. | `main/SessionController.kt` → `TAP_DEBOUNCE_MILLIS` |
| Local sample/session capacity | 100,000 samples / 1,000 sessions | Bounds pending local data; acknowledged payloads/finished metadata are consumed atomically, freeing capacity. Reaching a bound stops/refuses capture without evicting pending rows. Rebuild to change. | `main/RecordingStore.kt` constructor defaults |
| Local sample payload budget | 64 MiB | Sum of retained sample JSON bytes, excluding database/index overhead and start/end intents. Stop intents remain permitted at the sample budget. | `main/RecordingStore.kt` → `maxSampleBytes` |
| Disk reserve | 8 MiB | Refuse Start/new samples below this free-space threshold; Stop/recovery can use the reserve. External disk failure can still prevent a journal commit. | `main/RecordingWorker.kt` → `RESERVED_BYTES` |
| Queued disk samples | 256 | Bounds in-flight sample work; overflow stops recording and retains committed data. Control writes retain queue space. | `main/RecordingWorker.kt` → `maxQueuedSamples` |
| `hudColor` | `#FFBF00` (amber) | Opaque `#RRGGBB` color for metric numbers, labels and icons on both displays. Session and battery status retain their own colors. | `raspberry_pi_hub/build.gradle.kts` → `BuildConfig.HUD_COLOR`; `maverick/HudAppearanceConfig.kt` |
| `hudBrightness` | `200` | Integer 1–255, applied through the glasses SDK when ready, including reconnects. PU preview reflects color; brightness must be judged on the glasses. | `raspberry_pi_hub/build.gradle.kts` → `BuildConfig.HUD_BRIGHTNESS`; `maverick/MaverickDisplay.kt` |
| HR / Atlas address | Unassigned | Explicit phone/PU selection from the Pi's BLE scan; saved locally per hub. Different addresses required. An open session, including paused, blocks equipment changes. Explicit phone Connect retries a non-ready selected source immediately. | `main/SensorSelection.kt`; `main/SessionActivity.kt`; `main/HubEquipment.kt` |
| HR freshness | 5,000 ms | At or above this age, BPM becomes unavailable. Uses valid notification reception time; reported no-contact or zero BPM also hides HR. Rebuild to change. | `main/LiveTelemetry.kt` → `HR_STALE_MS` |
| Atlas freshness | 2,000 ms | At or above this age, all Atlas fields become unavailable. Unrelated/malformed packets do not refresh the age. Rebuild to change. | `main/LiveTelemetry.kt` → `ATLAS_STALE_MS` |
| Live publish interval | 250 ms | Shared HUD/PU metrics and freshness evaluation; host monotonic clock. Rebuild to change. | `main/LiveSensorService.kt` → `PUBLISH_INTERVAL_MS` |
| BLE progress timeout | 15,000 ms | Scan/setup or absence of valid data closes that source and starts a retry. Rebuild to change. | `main/BleSensorConnection.kt` → `PROGRESS_TIMEOUT_MS` |
| Sensor retry backoff | 3,000–30,000 ms | Doubles per failure, resets after a valid packet; independent per selected source. Rebuild to change. | `main/BleSensorConnection.kt` → `INITIAL_RETRY_MS`, `MAX_RETRY_MS` |
| Glasses retry backoff | 3,000–30,000 ms | Glasses discovery/connection retries after disconnection/failure; resets when SDK is ready. Rebuild to change. | `maverick/MaverickDisplay.kt` |

For example, `-PhudColor='#FFBF00' -PhudBrightness=200` selects the default appearance.

The simulator emits a UI sample every 1,000 ms while an active session is foregrounded.
The flag controls synthetic input and never disables the physical
glasses connection or HUD rendering. Mock values are displayed on glasses and PU together.
All metric pages name their required sensor; independent availability uses the
freshness limits above. The heart and satellite icons are crossed out when their
source is unavailable. The Course–Heading Offset page and formula are documented in the
[hub guide](../raspberry_pi_hub/README.md#controls-and-display).

Sailing heel and trim oscillate across zero over a 12-second period; their
amplitudes are 17 and 5.5 degrees. Synthetic provenance remains explicit in source
code, accessibility descriptions, mock controls and test evidence, without a HUD banner.
Android Back confirmation expires after 8,000 ms; tap/Stop does not require it. These constants live in
`main/SessionActivity.kt` and `SessionController.END_CONFIRMATION_MILLIS` and require
a rebuild to change. See the [hub guide](../raspberry_pi_hub/README.md) for controls
and verification.

Other configuration remains pending:

| Area | Parameters to document |
| --- | --- |
| Devices | Multi-rider assignment and device ownership across hubs |
| Telemetry | Persistence/upload sample contract and device-origin timestamps |
| Storage and sync | Production device authentication/assignment and deployment endpoint; current emulator limits/retention are in the hub guide |
| Motion | Calibration, sampling rate and analysis window |

For each parameter, record its name, purpose, value/default, units, source location and whether a change requires restart or rebuild. Secrets are documented separately through the component templates.

## Dashboard

Pass public settings using Flutter `--dart-define`; changes require a web rebuild.
The [client entry point](../flutter_app/lib/main.dart) configures Firebase Auth;
the [API client](../flutter_app/lib/api.dart) selects the REST/SSE endpoint.

| Parameter | Default | Purpose |
| --- | --- | --- |
| `USE_FIREBASE_EMULATORS` | `true` | Auth connects to `127.0.0.1:9099`; no production credentials are needed. |
| `API_BASE_URL` | `/api/v1` | Same-origin backend through Hosting. Override for local hot reload only as documented in the client guide. |
| `FIREBASE_PROJECT_ID` | `demo-aerovision` | Public Firebase project identifier. |
| `FIREBASE_API_KEY` | Empty | Public Firebase web key for a future production build; emulator uses a demo value. |
| `FIREBASE_APP_ID` | Empty | Public web app identifier for a future production build; emulator uses a demo value. |
| `FIREBASE_SENDER_ID` | `1234567890` | Public Firebase sender identifier; replace for a future production build. |

A production build must explicitly disable emulators and supply real public
Firebase configuration. These values are not service-account credentials.
Emulator ports and Hosting rewrites live in [firebase.json](../firebase.json);
admin credentials stay outside Git and client bundles.

Phone account assignment optionally uses public `HUB_SIGNING_PUBLIC_KEY` (base64 EC SPKI) in the Firebase client configuration. Backend private `HUB_SIGNING_KEY_B64` is a Secret Manager secret, never a client setting or Git file. Preserve the key across deployments; see [account contract](../contracts/controller-accounts.md).

Physical button/pixel build options, button enable/debounce settings and their defaults are defined in the [physical controls contract](../contracts/physical-controls.md#hardware-boundary-and-configuration). Pin selection alone does not provision Android GPIO permissions; see the contract for per-app button and SMI setup.

`-PnativePhysicalProbe=true` packages the debug-only read-only native hardware probe. Default false; release APKs omit it. It does not enable GPIO, PWM, DMA or pixel output. See the [native evaluation](../contracts/physical-controls.md#historical-native-android-evaluation--2026-12-27). The separate `physicalPixelsEnabled` opt-in packages the writing driver.
