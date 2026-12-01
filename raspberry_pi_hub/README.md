# Android hub

The native Android application implements **UI-only sessions with synthetic metrics**.
No sensors, database, upload or session recording are connected. The PU is the
Android Pi screen; the coach Flutter client remains a separate component.

`main/` owns session state, simulation and the PU Activity. `maverick/` owns HUD
geometry, SDK rendering, the offline preview and touch translation. Gradle maps
these flat directories to one application, following
[Architecture](../Documentation/ARCHITECTURE.md). Tests use `tests/unit/` and
`tests/android/`. Kotlin sources use AGP 9's
[Kotlin source sets](https://developer.android.com/build/migrate-to-built-in-kotlin#configure-kotlin-source-sets).

The requested sketch was not available in the task/workspace. Layouts follow the
written page specifications and the existing Maverick fixture's native SDK and
PU preview convention.

## Build and run

Requires JDK 17+, Android SDK platform 36 and the Gradle wrapper. The private
Everysight Maven repository requires `github.user` and `github.token` in this
folder's ignored `SECRETS.local.properties`, or `GITHUB_ACTOR` and `GITHUB_TOKEN`.
The token needs package read access. The bench fixture has independent local
credentials; never commit credentials into build scripts.

For glasses, keep `glasses_sdk.key` at the repository root. Gradle copies it into
generated assets; it remains ignored. Without a key, the offline PU simulation
remains available, but SDK authentication requires a valid key.

From the repository root, using this workspace's local tool locations:

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$PWD/local_data/android-sdk"
export GRADLE_USER_HOME="$PWD/local_data/android-gradle"
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon assembleDebug testDebugUnitTest
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon installDebug
```

Launch **AeroVision** on the Pi. The app requests Bluetooth permissions and
automatically connects to configured glasses. On a new installation it scans for
six seconds and connects to a single discovered Maverick; multiple matches open
a device picker. **Connect glasses** retries. The current HUD page is resubmitted
after authentication, independently of `simulatorEnabled`: mock values are sent
to the physical glasses and PU together. A disconnect leaves the session active. With glasses ready, the
PU shows SDK `PreviewView` output. Otherwise it shows the same scene through an
offline Canvas renderer; text rasterization can differ from the glasses.

## Controls and display

- **Start Session**, or side tap while ready: open HR.
- **Next page**, or one side swipe in either direction while active: HR →
  course/speed → speed/heel/trim → blank → HR. Session identity/start time stay
  unchanged. A tap does not change the active metrics page.
- **End Session…**, Android Back, or side long tap: request confirmation.
  Choose **End Session** on the PU or swipe forward on the glasses to end.
  **Cancel**, side tap/backward, or an eight-second timeout cancels.
  Repeating a long tap does not confirm. Ending returns to ready without saving.

The mapping uses Sport SDK 2.6.2 `Screen.onTouch(TouchDirection)` and enables touch
only. See the vendor [samples](https://github.com/everysight-maverick/samples/tree/main/android)
and [display capabilities](https://everysight.github.io/maverick_docs/sdk-engine/display/).
The HUD uses a 640×400 `FullScreen`, green native vector lines and stock small text,
fixed numeric cells, a lower metrics layout and a small red dot at the top right
throughout an active UI session. The dot does not represent persistent recording.
The blank page keeps only that dot and remains in the active session; a swipe
returns to HR. Simulation banners, page counters and angle-unit labels are omitted.
COG and speed are spaced farther apart. HR has a vector heart. Heel/trim keep short labels and
show unsigned magnitudes with native vector direction arrows. Negative heel
points diagonally left/down; positive heel points diagonally right/down.
Negative trim points down; positive trim points up. A displayed zero or missing
value has no direction arrow. These are synthetic UI sign conventions; physical
sensor-axis mapping is not implemented. Unavailable, non-finite and out-of-range
values show `--`. Speed reserves two digits before the decimal (`99.9` maximum).
Formatting limits are 999 bpm, 99.9 speed units and ±180.0
degrees; these are UI bounds, not validated sensor ranges.

The **Mock data** switch and **Sailing / Wide / Missing values** selector are
simulator controls. Turning mock data off cancels its ticks and clears values.
The red dot derives only from session state, independently of mock-data mode.
Sailing mock angles periodically become positive and negative so arrows visibly change.
UI state survives Activity recreation in memory; process death/relaunch starts
ready. Gesture hints and session explanations are kept out of the display; use
this guide for controls. Updates pause while the Activity is not foregrounded. Public parameters,
units and defaults are owned by [Parameters](../Parameters/README.md).

## Verification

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
Software UI tests disable automatic Bluetooth connection through an internal
launch extra. The real-display fixture connects normally, then disables physical
touch during scripted callbacks and timed screenshots so wearer input cannot
alter its fixtures. The regular app always enables touch after authentication.

Instrumentation retains synthetic screenshots in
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
