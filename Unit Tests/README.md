# Implementation tests

The Garmin and Atlas experiments have moved to
[sensor_understanding/](../sensor_understanding/README.md). They investigate the
sensors before integration and are separate from the Raspberry Pi implementation.

The production Android hub has unit and instrumentation tests in
`raspberry_pi_hub/tests/`, plus the requested button unit tests in
[`session_button/`](session_button/), all registered in the hub Gradle source sets. See the
[hub guide](../raspberry_pi_hub/README.md) for commands, coverage, evidence and the
opt-in physical-display and three-device live integration tests. Production tests
cover both decoders, serialized BLE setup, independent freshness, contact loss,
input-mode isolation and session boundaries. Follow [Development](../Documentation/DEVELOPMENT.md)
for future verification.

[Maverick hardware integration](maverick/README.md) uses a standalone Android
test fixture in this directory, separate from the production hub. It is being
introduced in four verified phases, starting with MCP and SDK dependency setup.

[Garmin HRM tests](garmin_hrm/README.md) is a standalone Flutter fixture with
synthetic-data unit tests and a live Bluetooth heart-rate check on the Pi.

[Vakaros Atlas tests](vakaros_atlas/README.md) is a standalone native Android
fixture with synthetic discovery/setup/decoder checks, live BLE detection and
connection, and Logcat values for human GPS, trim and heel validation. It runs
from ADB without a screen; its optional Pi display shows the same live receiver.

[Firebase Pi app](firebase/pi_app/README.md) is a standalone Flutter fixture with
synthetic-data unit tests and a live check that creates a Firestore entry (UUID
and timestamp) from the Pi over the Firebase REST APIs.

## Physical session button unit tests

- [PhysicalControlsTest.kt](session_button/PhysicalControlsTest.kt): debounce, short/long
  classification, held/release safety, shared glasses/button actions, session identity
  and save failures.
- [SysfsSessionButtonTest.kt](session_button/SysfsSessionButtonTest.kt): synthetic
  per-pin filesystem, input direction/readiness checks and HIGH/LOW/error reads.

These run without a Pi as part of `testDebugUnitTest`. To select only button tests
from the repository root (SDK/JDK setup is in the [hub guide](../raspberry_pi_hub/README.md)):

```sh
raspberry_pi_hub/gradlew -p raspberry_pi_hub testDebugUnitTest --tests org.aerovision.hub.PhysicalControlsTest --tests org.aerovision.hub.SysfsSessionButtonTest
```

The opt-in actual GPIO check stays in `raspberry_pi_hub/tests/android/SessionButtonAndroidTest.kt`;
it is an Android/hardware check, not a unit test. No test source is duplicated.

## Standalone controller hardware fixtures

These are separate Android apps, as requested before production integration:

- [Button fixture](button/README.md): real GPIO23 input, a labeled synthetic
  session/counter, fixture-only local save, and automated classification tests.
- [LED fixture](leds/README.md): five-pixel preview, manual status inputs,
  shared native GPIO18 SMI/DMA output and transport tests. Production mapping,
  cleanup and failure-isolation tests in [`leds/hub/`](leds/hub/) run with the hub.

They have their own package IDs and no network permission. Installing them does
not replace the hub. Their demo sessions/statuses are not production telemetry.
