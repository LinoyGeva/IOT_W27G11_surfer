# AeroVision

**SURFER · Group 11 · Technion ICST**

AeroVision provides windsurfing telemetry through a heads-up display and a coach application. A Raspberry Pi 4 running Android collects sensor data, drives Everysight Maverick glasses, and synchronizes sessions with the cloud.

**Stage:** [native Android live integration](raspberry_pi_hub/README.md) of the
Garmin HR band, Vakaros Atlas and Maverick HUD, with an explicit optional simulator.
Local recording and emulator synchronization are implemented, with bounded
physical Pi checks recorded in the hub guide. Team members:
pending confirmation.

Dashboard Phase 8 adds admin live/historical logs, filters, stable table/details
views and recoverable pause/resume to the Flutter web/Firebase
application, verified locally with Firebase Emulators and synthetic fixtures. See the
[local run instructions](cloud/README.md#run-locally). The telemetry
[contracts](contracts/README.md) document implemented formats and the
[current database design](contracts/firestore.md). Physical sensor interpretation
still needs teammate confirmation; production uploads/deployment remain disabled.

Integration checkpoint 9D adds authenticated, recoverable uploads from the local
SQLite queue to Firebase Emulators, following the [controller contract](contracts/controller-integration.md).
Kotlin-to-Firebase checks use synthetic accounts/data. Checkpoint 9E adds initial
native runtime, wearer gestures and real HR/Atlas uploads over direct Wi-Fi with
ADB disconnected; verification limits belong to the
[hub evidence](raspberry_pi_hub/README.md#verification). Dashboard UI improvements
remain planned on the preserved dashboard branch.

## Project guide

| Document | Purpose |
| --- | --- |
| [Architecture](Documentation/ARCHITECTURE.md) | Components, source directories and device integration |
| [Development](Documentation/DEVELOPMENT.md) | Implementation sequence, configuration and verification |
| [Firestore database design](contracts/firestore.md) | Implemented paths, stored fields, writers, receipts/jobs and known gaps |
| [Dashboard and controller contracts](contracts/README.md) | Boundary models, integration behavior, metric registry and executable contract checks |
| [Sensor understanding](sensor_understanding/README.md) | Per-sensor bench tools, protocol notes and investigation evidence |
| [Course submission](Documentation/COURSE_SUBMISSION.md) | Required deliverables and unresolved course details |
| [Project proposal](<agent_docs/project proposal.pdf>) | Original proposal; available locally in the ignored agent_docs directory |

## Repository

```text
raspberry_pi_hub/
  main/            Hub startup, processing, storage and upload
  garmin_hrm/      Heart-rate device implementation
  vakaros_atlas/   Board device implementation
  maverick/        Glasses SDK and display implementation
flutter_app/       Coach application
cloud/             Backend and access rules
contracts/         Shared data definitions
sensor_understanding/  Per-sensor bench tools, protocols and investigation history
Unit Tests/        Hardware checks and implementation test guidance
Parameters/        Public configuration catalog
Documentation/     Design, development and course requirements
Assets/            Poster and project media
agent_docs/         Local agent instructions and proposal
```

## Hardware

Planned quantities for one rider; equipment availability remains to be confirmed.

| Item | Quantity | Function |
| --- | --- | --- |
| Raspberry Pi 4 | 1 | Android hub |
| Garmin HRM-Dual | 1 | Heart-rate input |
| Vakaros Atlas 2 | 1 | Board telemetry; [observed live protocol and validation](sensor_understanding/vakaros_atlas/README.md#main-live-packet-layout) |
| Everysight Maverick | 1 | HUD and motion readings |
| Storage, power, enclosure and network equipment | To determine | Deployment |

## Software versions

| Component | Tested version |
| --- | --- |
| Pi Android image and API level | emteria 14.16.0, Android 14 / API 34, arm64-v8a; Maverick handshake verified; image checksum not recorded |
| Android hub | Gradle 9.1.0, Android Gradle plugin 9.0.1, JBR 25.0.3, compile/target API 36, minimum API 30, Maverick SDK 2.6.2; 9D: 64 local JVM tests plus Kotlin/Firebase integration passed; debug/release and test APK builds passed; lint 0 errors / 33 warnings; hardware verification pending; see [verification](raspberry_pi_hub/README.md#verification) |
| Maverick test build | Gradle 9.1.0, Android Gradle plugin 9.0.1, JDK 25.0.3 |
| Vakaros test build | Gradle 9.1.0, Android Gradle plugin 9.0.1, JBR 25.0.3, compile/target API 36; [test results and manual checks](<Unit Tests/vakaros_atlas/README.md#verification-status>) |
| Maverick SDK and device firmware | SDK 2.6.2; firmware reported by SDK: 124; handshake, IMU read, visible HUD write and Pi HUD preview verified; [bench limitations](<Unit Tests/maverick/README.md>) |
| Flutter web client | Flutter 3.50.0, Dart 3.14.0; analyzer, 120 client tests and release web build passed; [client guide](flutter_app/README.md) |
| Firebase backend | Node.js 22.24.0, TypeScript 7.0.2, Admin SDK 14.6.0, Functions SDK 7.4.0, CLI 15.38.1, Firestore emulator 1.22.0, JBR 25.0.3; 83 emulator tests passed; [backend guide](cloud/README.md#verification) |
| Dashboard/controller contract checks | Python 3.9.6, jsonschema 4.25.1; 24 synthetic contract checks passed; [command and limitations](contracts/README.md#verification) |

Record versions after successful builds and device tests.

## Submission figures

The final connection diagram belongs in [Documentation/connection diagram/](<Documentation/connection diagram/>), and the poster in [Assets/](Assets/). Both are pending; embed their final images here before submission.

Part of the [Interdisciplinary Center for Smart Technologies](https://icst.cs.technion.ac.il/), Taub Faculty of Computer Science, Technion.
