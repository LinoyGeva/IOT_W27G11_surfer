# Development

## Implementation sequence

1. Select and boot Android on the Pi. Record image source, release/checksum, API level, ABI, power setup and Bluetooth/Wi-Fi behavior.
2. Extend the Android hub in `raspberry_pi_hub/`, whose source sets map to the four folders listed in the [hub guide](../raspberry_pi_hub/README.md). Keep the flat layout; Java/Kotlin package declarations do not require the repository to mirror a long package path.
3. Run a minimal app and the Maverick vendor sample on the actual Pi. Verify an HRM notification and investigate Atlas live access before committing to its fields.
4. Agree on one sample contract. Implement sensor → telemetry → HUD, then local persistence, cloud ingestion and coach display.
5. Test concurrent links and interruption/recovery before adding further features.

Add build, install and test commands to the relevant component README when they have been verified. Record tested versions in the root README. The hub implements live sensor-to-HUD sessions. Dashboard Phase 8 adds admin live/historical logs with authorized catch-up, bounded tables and pause/resume; production uploads remain disconnected. See the [backend guide](../cloud/README.md) for run commands and verification.

Implement the dashboard in reviewable phases, committing each phase and waiting
for user review and feedback before continuing. Phase 0 contract checks are in
the [contracts guide](../contracts/README.md); backend readiness and controller
coordination are tracked in the [backend guide](../cloud/README.md).

Maintain the [current Firestore design](../contracts/firestore.md) with persistence
changes. It owns document paths/fields and storage semantics; JSON schemas cover
boundary models, while runtime code remains authoritative for enforcement.

Controller integration proceeds in separate review checkpoints defined by the
[integration contract](../contracts/controller-integration.md#incremental-implementation-and-acceptance).
Checkpoint 9A records the handoff and payload schemas. Checkpoint 9B implements
authenticated start/end/sample ingestion in the demo emulators. Checkpoint 9C
adds Pi tap-controlled recording and a durable local outbox, verified with JVM
and on-disk SQLite checks. Checkpoint 9D adds authenticated local-emulator sync,
verified with Kotlin/Firebase replay and account-switch checks. Initial 9E native
runtime, wearer-gesture and live sensor checks are recorded in the
[hub verification](../raspberry_pi_hub/README.md#verification), including direct
Wi-Fi upload without ADB and endpoint-interruption recovery. Full reconciliation,
physical Wi-Fi loss and power interruption verification remain pending. Keep web/UI work as a
separate continuing workstream.

## Configuration

Document public settings in [Parameters](../Parameters/README.md). Component secrets templates use `SECRETS.example.*`; local copies use `SECRETS.local.*` and are ignored by Git. Component guides describe the implemented configuration paths. Client applications must not contain backend administrator credentials.

## Verification

| Area | Check |
| --- | --- |
| Parsing | Packet flags, lengths, units, invalid and missing fields |
| Freshness | Source loss becomes visible; old records never appear current |
| Recovery | Reconnect leaves one listener; independent sources continue |
| Persistence and upload | Bounded queue, overflow behavior, restart recovery and idempotent retries |
| Concurrency | HRM, board and glasses active together under upload load |
| Isolation | Rider/session assignments and cloud access rules prevent data mixing |
| Motion | Axes, calibration and original sample timing are preserved |

Keep exploratory sensor receivers, protocol notes and bench experiments in
[sensor_understanding](../sensor_understanding/README.md), under one subdirectory
per sensor. Their local decoder/harness regression checks remain alongside those
tools; they are not the Android/Pi implementation's test suite. Add unit tests
for production logic and separate Android runtime/hardware tests using the hub's
configured source sets. See
[implementation test guidance](<../Unit Tests/README.md>).

For a hardware result, record the commit, device/image/SDK versions, setup, input mode, expected behavior, observed result and limitation. Report measured latency and losses with the clock method and workload. Synthetic or replay input must remain identifiable throughout the pipeline.
