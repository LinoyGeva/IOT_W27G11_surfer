# System architecture

## Deployment

```mermaid
flowchart LR
    HR[Garmin HRM-Dual] -->|BLE| HUB["Raspberry Pi 4 · Android"]
    V[Vakaros Atlas 2] -->|BLE| HUB
    HUB -->|"Maverick SDK / Bluetooth"| HUD[Maverick glasses]
    HUD -. Motion readings .-> HUB
    HUB -->|Internet| CLOUD[Cloud]
    CLOUD --> COACH[Coach application]
```

The hub is one Android application running directly on the Pi. It owns acquisition, processing, local persistence, display and upload. Initial Android, Bluetooth, SDK and direct Wi-Fi checks are recorded in the [hub verification](../raspberry_pi_hub/README.md#verification); sustained operation and physical interruption testing remain pending.

`HubApplication` also owns application UTC calibration beside recording and
upload. Its [clock contract](../contracts/controller-integration.md#application-clock-calibration)
defines initialization, offline readiness and fixed session time anchors.

## Implementation directories

```text
raspberry_pi_hub/
  main/            App startup, sessions, telemetry, storage and cloud upload
  garmin_hrm/      Heart-rate connection and decoder
  vakaros_atlas/   Board connection and decoder
  maverick/        Glasses SDK, HUD and motion readings
```

All four folders belong to one Android application. Device code emits readings and connection status to the hub; it does not own persistence or cloud upload. Keep shared logic in `main/` until its size warrants a further split.

| Device | Interface | First integration result |
| --- | --- | --- |
| Garmin HRM-Dual | Android BLE | Real notification and verified flag-aware decoding |
| Vakaros Atlas 2 | BLE GATT; [bench protocol](../sensor_understanding/vakaros_atlas/README.md) | Validate screen agreement and the adapter on the Android Pi |
| Maverick | Android SDK | Sample visible on glasses from the Pi; motion timing/calibration recorded |

Sensor exploration lives separately in `sensor_understanding/<device_name>/`:
bench receivers, packet investigation and hardware observations. For a future
device, add that investigation folder and its eventual adapter directly under
`raspberry_pi_hub/<device_name>/`. Implementation unit tests belong to the production module's configured test
source sets, not the sensor investigations. The button tests requested under
`Unit Tests/session_button/` and LED integration tests under `Unit Tests/leds/hub/`
are registered in the hub module's test source set. Standalone button/LED apps
remain under `Unit Tests/` and share production LED transport sources.
No extra package hierarchy is needed in the repository layout.

The Flutter web dashboard for coaches, surfers and administrators lives
in `flutter_app/`, backend code in `cloud/`, and shared payload definitions in
`contracts/`. The [current database design](../contracts/firestore.md) owns the
implemented storage boundary; the [backend guide](../cloud/README.md) owns run and
deployment commands. Both Pi and browser use the authenticated backend; only
trusted backend code accesses Firestore. Add subdivisions when implementation
requires them.
