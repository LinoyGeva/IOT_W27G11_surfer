# Vakaros Atlas test

Minimal standalone Android fixture for the Pi: scan, choose a device, connect,
and show live SOG plus GPS/heading/trim/heel candidates on screen and in **Logcat**. It is separate
from the hub app. A foreground service runs independently of the optional screen.
There is no mock-data mode, selection by name or calibration
algorithm.

The [protocol reference](../../sensor_understanding/vakaros_atlas/README.md)
owns UUIDs, activation and field offsets. This fixture uses that observed
Atlas2,0 / firmware 0.32.0 exchange; compatibility with other firmware is unknown.
The user confirmed SOG and COG screen agreement; the protocol reference owns the field
mapping and units, and the
[investigation](../../sensor_understanding/vakaros_atlas/INVESTIGATION.md#13-inspecting-the-unknown-live-scalar-at-offset-28)
records that confirmation. The screen shows **SOG in knots** beside the raw m/s
value. Coordinates and heading remain candidates. The protocol reference owns the
current field-validation status, including heel/trim confirmation.
Heading is exposed as a candidate, with true/magnetic reference unknown; it is
not labelled `hdg_true` or COG. Native **COG** is decoded separately;
the [packet specification](../../sensor_understanding/vakaros_atlas/README.md#main-live-packet-layout)
owns its byte encoding and current validation status. GPS fix status is
unavailable. The CSV's fields do not define this BLE packet's layout.

## Build and unit tests

From the repository root, with the existing local Android toolchain:

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$PWD/local_data/android-sdk"
export GRADLE_USER_HOME="$PWD/local_data/android-gradle"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
"Unit Tests/vakaros_atlas/gradlew" -p "Unit Tests/vakaros_atlas" --no-daemon \
  assembleDebug testDebugUnitTest lintDebug
```

Requires JDK 17+, Android SDK 36; minimum Android API 30. No private SDK,
credentials, Flutter, Connect app or cloud service is needed. The wrapper is the
same Gradle 9.1.0 version used by the other native Android fixture.

The unit tests use **synthetic input**, without Bluetooth hardware:

| Area | Automated check |
| --- | --- |
| [DetectionTest.kt](src/test/java/DetectionTest.kt) | Name/service hints, unnamed and unrelated advertisements |
| [ConnectionTest.kt](src/test/java/ConnectionTest.kt) | Main then auxiliary subscription acknowledgements, activation only after both and only once, rejection of wrong order, fresh setup on reconnect, bounded retry delays and reset |
| [ValuesTest.kt](src/test/java/ValuesTest.kt) | GPS/heading/angle extraction, U16 little-endian COG including values above 255°, 0/45/90° attitudes, signed wrapping, truncation, independent missing fields, and SOG conversion |
| [FreshnessTest.kt](src/test/java/FreshnessTest.kt) | Missing readings and the two-second stale boundary |

These checks do not prove physical detection, connection or value accuracy.
Each file contains one independent test. Run all four with `testDebugUnitTest`,
or select one, for example:

```sh
"Unit Tests/vakaros_atlas/gradlew" -p "Unit Tests/vakaros_atlas" --no-daemon \
  testDebugUnitTest --tests org.aerovision.vakarostest.DetectionTest
```

## Run without a screen

Enable Pi Bluetooth and wireless debugging, power on the Atlas and close other
apps connected to it. From the repository root, replace the endpoint and address
with your Pi and the exact Atlas address found in its BLE scan:

```sh
export ANDROID_SERIAL="PI_IP:PORT"
export ATLAS_ADDRESS="AA:BB:CC:DD:EE:FF"
adb connect "$ANDROID_SERIAL"
adb -s "$ANDROID_SERIAL" install -r -g \
  "Unit Tests/vakaros_atlas/build/outputs/apk/debug/vakaros-tests-debug.apk"
```

`-g` grants the runtime Bluetooth/notification permissions during installation,
so there is no permission dialog to tap. Android 11 additionally needs location
services enabled for scanning. Android 12+ uses Nearby devices permissions.

**1. Detect available BLE sources first**, without connecting:

```sh
adb -s "$ANDROID_SERIAL" shell input keyevent KEYCODE_WAKEUP
adb -s "$ANDROID_SERIAL" shell am start-foreground-service \
  -n org.aerovision.vakarostest/.AtlasTestService --es action scan
adb -s "$ANDROID_SERIAL" logcat -T 1 -v time 'VakarosTest:I' '*:S'
```

Discovery lists named and unnamed advertisements with address, RSSI, advertised
services and an Atlas hint, then logs **SCAN_COMPLETE** with source counts after
ten seconds. It makes no GATT connection and sends no activation command.
Android can pause [unfiltered BLE scans while its display state is asleep](https://developer.android.com/reference/android/bluetooth/le/BluetoothLeScanner#startScan(android.bluetooth.le.ScanCallback));
the ADB wake command enables broad discovery without opening an Activity or
requiring screen interaction. The address-filtered connection scan below also
works while asleep. This fixture lists BLE advertisements; it is not a detector
for every possible hub interface or a proof of device compatibility.

**2. Connect to the selected exact address** and receive values:

```sh
adb -s "$ANDROID_SERIAL" shell am start-foreground-service \
  -n org.aerovision.vakarostest/.AtlasTestService --es device "$ATLAS_ADDRESS"
```

In a second terminal, watch its Logcat output:

```sh
adb -s "$ANDROID_SERIAL" logcat -T 1 -v time 'VakarosTest:I' '*:S'
```

A ten-second scan looks only for the supplied address, logs **DETECTED**, then
connects and reports subscriptions, activation and **STREAMING**. Each **VALUE**
line includes raw SOG in m/s, SOG in knots, GPS coordinates and raw/signed angles.
It also includes `headingCandidateDegrees` with `heading_verified=false`, and
`cogDegrees` with `cog_mapping=human_screen_confirmed`. Both are direct packet fields;
no COG estimate is calculated from positions.
The receiver also logs raw packet/channel evidence, `input_mode=live`, source
address, UTC and monotonic reception time. A setup step without progress fails
after 15 seconds. Missing valid packets become **STALE** after two seconds;
unrelated packets cannot keep values fresh.

The foreground service owns the single BLE connection and holds a partial wake
lock during the test, so it continues when the display sleeps or the Activity
closes. The explicit address filter allows detection with the display asleep.
The service stays running until stopped. After a disconnect, timeout or setup
failure it retries only the selected address, up to five times with delays of
2, 4, 8, 16 and 30 seconds. Each attempt closes the previous GATT connection,
clears old values and repeats subscriptions and activation. The retry budget
resets on the first valid telemetry packet, not merely a successful connection.
Logcat and the optional screen show `RETRY` and `RETRIES_EXHAUSTED`. After
exhaustion the service remains available; repeat the start command or use Scan
to begin a new run. Stop cancels pending retries. Discovery-only scans do not
connect or retry. The service does not restart after process death/reboot. No device
is selected by name alone. Confirm physical identity by powered-off/on scans
before using a new address; do not copy the Mac identifier from the investigation.

Stop the test (works even while its visual display is open):

```sh
adb -s "$ANDROID_SERIAL" shell am startservice \
  -n org.aerovision.vakarostest/.AtlasTestService --es action stop
```

Stopping disconnects BLE, clears values and releases the service's wake lock.
Ctrl+C in the Logcat terminal only stops viewing logs; use the stop command to
stop the receiver. Save captures under ignored `local_data/` if keeping evidence.

If a reconnect reports Android BLE status `133`, close Connect and any Mac
collector before retrying. The fixture reports this as a connection failure and retries;
successful detection alone does not establish a working stream.
Retries also contain Bluetooth permission exceptions without crashing the receiver,
but cannot repair Android stack faults or grant system-only permissions.

Reconnect-change verification (2026-12-07, working changes based on `097b3f6`):
`assembleDebug`, all four unit tests
and `lintDebug` passed. The updated APK on the same Android 14/API 34 Pi received
164 live samples and stopped cleanly via ADB, with no subsequent connection in
the five-second observation window. No source disconnect occurred during that
run, so automatic recovery after physical source loss remains a hardware check;
retry delays, exhaustion and reset were checked with synthetic unit input.
Ignored live logs: `local_data/vakaros_atlas/retry-20261207/`.

## Optional visual display

Open **Vakaros test** on the Pi, or launch it remotely:

```sh
adb -s "$ANDROID_SERIAL" shell input keyevent KEYCODE_WAKEUP
adb -s "$ANDROID_SERIAL" shell am start -n org.aerovision.vakarostest/.AtlasActivity
```

It shows the same running service's values without reconnecting. You can open,
background and reopen it during the ADB run. The **Scan / retry** button also
supports manual discovery and device selection; **Stop test** stops the shared
receiver. An **Atlas hint** remains a name/service hint, not proof of identity.
**Log reference + current values** records your typed Atlas reading/physical
reference with a fresh sample, or unavailable if stale, without applying offsets.

## Human validation and calibration

Record the commit plus any working changes, Pi image/API, Atlas firmware,
mounting/orientation, Atlas zero offsets/damping and your comparison reference.
Use a known angle reference and the physical Atlas screen simultaneously.

| Check | Procedure and evidence |
| --- | --- |
| Detection and connection | Compare powered-off/on scans and record the address. Confirm CONNECTED → subscriptions → activation → STREAMING. On source loss, values must become unavailable and retries must target the same address. Restore Atlas power to check recovery; Stop must cancel retries |
| Trim | Hold 0°, 45°, 90° on the trim axis; also check negative tilt direction. Log reference and observed Atlas/Pi readings at each pose |
| Heel | Repeat 0°, 45°, 90° on the heel axis, plus the negative direction; keep the other axis controlled |
| GPS / movement | Indoors, compare stationary, slow and faster movement in both directions. Record the physical Atlas display, coordinate candidates and SOG, with an independent velocity reference if available. Indoor loss of GNSS or no position change is inconclusive for movement accuracy; repeat with a usable fix outdoors if necessary |

The values check also compares **heading** with the Atlas compass display while
rotating in place through approximately 0°, 90°, 180° and 270°. Record the Atlas
true/magnetic setting, mounting offsets and damping; candidate decoding is not
proof of compass agreement. **COG** is the GPS direction of travel. Compare the
native COG with the Atlas COG display during straight-line movement
with a usable fix for broader accuracy/range checks; screen agreement has been
confirmed by the user. It must not be compared
with compass heading as if they were the same quantity. Timestamps in test logs
are host reception times; the native
live device timestamp remains unidentified.

Signed angles wrap into `[-180, 180)`; raw angles appear alongside them. This is
not a mounting correction. If you adjust the Atlas calibration or mounting,
record the change and repeat the poses. Record errors and choose acceptance
tolerances explicitly; neither decoded bytes nor changing numbers certify
agreement. SOG/COG screen agreement has been confirmed; GNSS fix validity and absolute
speed accuracy still need independent checks.

## Verification status

On 2026-12-07, `assembleDebug`, the four synthetic unit tests and `lintDebug`
passed using AGP 9.0.1 / Gradle 9.1.0 / JBR 25.0.3 / SDK 36. Lint reported
zero errors and 10 warnings (English UI strings, application icon/backup and
an API-31 manifest attribute). The user subsequently confirmed SOG and COG screen
agreement after conversion to knots; see the protocol reference for subsequent field-validation updates.

Headless verification on the same Pi started the service entirely through ADB,
with no Activity open and Android reporting `mWakefulness=Asleep`. Detection,
connection and live values succeeded. Opening the optional display and then
backgrounding it preserved the original stream with one activation. The ADB
stop command disconnected BLE and released the service and partial wake lock.
Evidence is local under `local_data/vakaros_atlas/headless-20261207/`. The HDMI
cable was not physically unplugged during this check.

The subsequent scan-only check observed 59 BLE advertisers (one Atlas hint),
reported the final counts, and made zero connections/activation writes. After
explicit address selection, the updated fixture received a finite heading
candidate and displayed/logged it with an unverified reference, alongside
`COG: --`. This verifies reception/display, not compass agreement or COG mapping.
Evidence is local under `local_data/vakaros_atlas/discovery-heading-20261207/`.
The later two-byte COG-candidate investigation is recorded in the
[protocol history](../../sensor_understanding/vakaros_atlas/INVESTIGATION.md#14-two-byte-cog-candidate-at-offset-32);
the user subsequently confirmed its screen match, and the fixture now displays
the field as COG. A raw-byte/log check matched 1,726 retained values with zero
decoder discrepancies.

A later reconnect returned status `133` twice, including once in a fresh fixture
process. After the user closed other receivers, repeating the same ADB start
command restored streaming. This records the observed recovery sequence, not a
diagnosis of Android status `133` or a guarantee of automatic recovery.

The fixture was installed and opened on the Pi (Android 14 / API 34,
arm64-v8a, build `AP1A.240405.002.B1`). Scanning found `ATLAS270EF`; the
connection completed both subscriptions and activation, then displayed and logged
live candidate packets. Selecting a non-Atlas device produced an explicit
missing-service failure. This establishes transport/display, not accuracy,
power-cycle identity verification or calibrated angle/velocity agreement.

Local screenshots, logs and source fingerprints are under ignored
`local_data/vakaros_atlas/pi-fixture-20261207/`. Initial Pi logs reported
December 1, and later logs December 7; timestamps were retained as reported,
without assuming a synchronized wall clock. Freshness uses the Pi's monotonic
reception clock. No cross-device
latency or synchronized screen comparison was measured. Atlas firmware was not
queried in this fixture run.
