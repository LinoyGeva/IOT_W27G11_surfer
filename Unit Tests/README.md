# Implementation tests

The Garmin and Atlas experiments have moved to
[sensor_understanding/](../sensor_understanding/README.md). They investigate the
sensors before integration and are separate from the Raspberry Pi implementation.

The production Android hub has unit and instrumentation tests in
`raspberry_pi_hub/tests/`, using the module's configured source sets. See the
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
