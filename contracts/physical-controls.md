# Controller button and five status pixels

This document owns the production hardware boundary. The
[recording contract](controller-integration.md) owns session persistence/upload.
Standalone fixtures remain under [Unit Tests](<../Unit Tests/README.md>).
The button integration changes its default input from GPIO17 to **GPIO23**;
`SessionButton`, `PhysicalSessionControl`, `PhysicalControlLoop` and the
`SessionController` lifecycle are reused, with no new session implementation.

## Implemented behavior

Normally open, active-low button: released HIGH, pressed LOW, internal pull-up.
The existing decoder samples monotonic time, debounces both edges for 50ms,
handles short press on release, and handles long press once at 1500ms while
consuming release. Held startup, read failure and backward time require a stable
release before rearming. The existing generation and cross-source guards prevent
an adjacent glasses/button action from controlling a changed session twice.

| State | Short press | Long press |
| --- | --- | --- |
| Idle / saved | Start a new session | No action |
| Recording | Pause | End and save |
| Paused | Resume the same session | End and save |

No glasses connection is needed. The existing recording worker retains sensor
samples, session identity, local persistence, Wi-Fi buffering and synchronization.
Save failure keeps its existing recovery behavior and never sets the saved LED.

| Pixel, in order | Green | Blinking orange/off | Red | Other |
| --- | --- | --- | --- | --- |
| Maverick | Bridge reports connected | SDK connecting/scanning/retrying | No connection attempt | Disabled glasses remain red |
| Atlas | BLE connected | Scanning/connecting/retrying | No connection attempt | Freshness is separate |
| HRM | BLE connected | Scanning/connecting/retrying | No connection attempt | Freshness is separate |
| Wi-Fi | Wi-Fi associated and live-upload queue confirmed empty | Radio enabling or observed supplicant scan/authentication/association | Unconnected with no observed attempt | Solid orange: associated with pending uploads or queue status not yet confirmed |
| Session | Recording | — | Durable local end transaction succeeded | Paused orange; off before first session |

Session red stays latched until a new session starts and resets to off on app
restart. Wi-Fi green means network association and a confirmed empty live-upload
queue, not guaranteed coach/backend reachability. Device connection states are
not inferred from measurements. All connection-attempt blinking is orange/off.

Wi-Fi backlog uses the durable `recording_outbox` joined to LIVE sessions across
**all owners**, including queued, retrying and held uploads. Synthetic fixture
records are excluded because they never upload. Records remain pending until
the existing uploader validates a server acknowledgment; this LED does not alter
queue contents or retries. Disconnected/searching Wi-Fi takes priority over the
buffer indication. Unknown/unreadable queue status stays orange while connected,
so green never implies an unverified empty buffer.

`AndroidPhysicalControls` still runs the existing 10ms button worker.
`AndroidStatusPixels` snapshots actual state on the main thread every 250ms and
runs a **separate** 50ms LED worker. `StatusPixelLoop` sends changed frames only;
live-upload counts are polled asynchronously on the existing recording worker,
at most once per second with one read outstanding; no SQLite reads run on the
main or LED thread. During recording, Wi-Fi color can change as records enter
the queue and batches are acknowledged.
Blinking uses monotonic phase. Pixel initialization/write/blackout failures latch
only the LED output off and log `AeroVisionPixels`; button, sampling, recording
and upload are independent. GPIO errors retain the existing `AeroVisionButton`
failure boundary. Foreground service/wake lifetime covers either hardware worker.

## Hardware boundary and configuration

- Button: BCM23 / physical16 → normally open switch → GND / physical14.
- Five WS2812B pixels: BCM18 / physical12 → first DIN; +5V physical4;
  GND physical6 and common ground.
- The bench used direct GPIO18 → DIN successfully. Permanent electrical margin
  still needs the proposed 74AHCT125 level shifter and 330Ω series resistor; see
  the [bench wiring notes](<../Unit Tests/leds/README.md#wiring-and-temporary-setup>).

| Public Gradle option | Default |
| --- | --- |
| `physicalButtonEnabled` / `physicalPixelsEnabled` | `false` / `false` |
| `physicalButtonBcm` / `physicalPixelsBcm` | `23` / `18` |
| `physicalDebounceMillis` / `physicalLongPressMillis` | `50` / `1500` |
| `physicalBlinkMillis` | `500` per half-period |
| `physicalPixelBrightness` | `32` out of 255 |
| `physicalPixelColorOrder` / `physicalPixelCycles` | `GRB` / `20` |
| `physicalPixelOrder` | `GLASSES,ATLAS,HR,WIFI,SESSION` |

`PhysicalControlsConfig` validates pins, roles, timing and brightness. The provided
SMI overlay supports **GPIO18 only**; changing a build pin does not configure
hardware or establish availability. Both features require separate administrative
provisioning. The Android app never requests root or changes GPIO modes.

## GPIO23 provisioning

The existing [`provision-session-button.sh`](../raspberry_pi_hub/tools/provision-session-button.sh)
resolves the `pinctrl-bcm2711` base, checks ownership, exports input, applies and
verifies pull-up, and grants only its value file to the installed hub UID as 0400.
BCM23 maps to sysfs GPIO535 on the reviewed image. Readiness is root-owned under
`/data/misc/aerovision-button/`. The unchanged `SysfsSessionButton` reads that
configured input. Successful migration retires the previous export only if its
marker, direction and UID prove it belongs to this hub; unrelated pins stay intact.

Stop recording and the app before migrating or changing a package UID. Substitute
the current ADB connection in `PI`:

```sh
adb -s "$PI" push raspberry_pi_hub/tools/provision-session-button.sh /data/local/tmp/aerovision-provision-button.sh
adb -s "$PI" shell 'sushell -c "sh /data/local/tmp/aerovision-provision-button.sh 23"'
```

For the existing emteria ready hook, install that reviewed script root-owned and
0755 as `/data/init.d/60-aerovision-session-button.sh`. Its saved `bcm` is reused
on boot. Do not reuse the older GPIO17 script/configuration.

## GPIO18 SMI provisioning

The [reviewed interface inventory](<../Unit Tests/leds/README.md#reviewed-emteria-interfaces>)
records why raw `rpi_ws281x` PWM is blocked by this kernel's absent `/dev/mem`,
and how the installed SMI/DMA modules support direct GPIO18 output instead.
The shared JNI driver and waveform encoder live under `raspberry_pi_hub/main/`;
the standalone LED app builds those same sources. No external microcontroller,
software-timed GPIO edges or hardcoded DMA channel is used.

The [`GPIO18-only overlay`](../raspberry_pi_hub/tools/gpio18-smi.dts) claims SD10
only. Never use the stock SMI overlay, which also claims button and other pins.
[`provision-status-pixels.sh`](../raspberry_pi_hub/tools/provision-status-pixels.sh)
checks the exact reviewed kernel, pin availability, matching vendor modules,
clock within 125MHz ±100ppm, DMAengine reservation, unchanged button pins and
per-app ownership. `/dev/smi` becomes hub UID0600; a root-owned readiness file
under `/data/misc/aerovision-pixels/` gates native open. SELinux is not weakened.
Fixture setup uses a separate state directory and UID and cannot steal the
running hub's device. Stop/release one owner before preparing another.

```sh
mkdir -p raspberry_pi_hub/build/statusPixels
# Requires host dtc; compile, do not edit a binary DTB.
dtc -@ -I dts -O dtb -o raspberry_pi_hub/build/statusPixels/gpio18-smi.dtbo raspberry_pi_hub/tools/gpio18-smi.dts
adb -s "$PI" push raspberry_pi_hub/tools/provision-status-pixels.sh /data/local/tmp/aerovision-provision-pixels.sh
adb -s "$PI" push raspberry_pi_hub/build/statusPixels/gpio18-smi.dtbo /data/local/tmp/aerovision-gpio18-smi.dtbo
adb -s "$PI" shell 'sushell -c "sh /data/local/tmp/aerovision-provision-pixels.sh prepare"'
```

Native settings are read back and the output is exclusively locked. The reviewed
kernel character driver transmits its previous bounce buffer before copying new
data; `deliverSmiFrame` primes then transmits every frame twice, including blackout.
The fixture's regression tests cover this exact shared transport. Timings are
programmed values, not oscilloscope measurements; the bench document records them.

Optional ready-hook files, root-owned: copy the helper to
`/data/misc/aerovision-pixels/provision.sh` (0644), compiled overlay to
`/data/misc/aerovision-pixels/gpio18-smi.dtbo` (0644), and
[`start-status-pixels.sh`](../raspberry_pi_hub/tools/start-status-pixels.sh) to
`/data/init.d/61-aerovision-status-pixels.sh` (0755). The helper recognizes
same-boot ownership and revalidates it; after reboot it discards only its stale
resource journal after checking that current kernel resources are unused.
Actual boot ordering must be verified on the device; copying hooks is not a reboot test.

To release, stop recording and the hub first, then run the helper with `release`.
It refuses any open SMI descriptor, removes only its own overlay/modules and
restores GPIO18's earlier input bias. No forced module unload, audio changes,
image reset or global device permissions are used. The kernel warns about memory
leaks when live overlay properties are removed; avoid repeated administrative
remove/reapply cycles. Normal application close sends blackout and releases its
FD, retaining the provisioned peripheral for the next launch. A forced process
kill/power interruption cannot promise an application blackout.

## Build and verification

Keep existing Firebase/phone configuration and add:

```sh
raspberry_pi_hub/gradlew -p raspberry_pi_hub -PphysicalButtonEnabled=true -PphysicalPixelsEnabled=true testDebugUnitTest assembleDebug assembleRelease assembleDebugAndroidTest lintDebug
```

NDK28.2.13676358/API30 builds the ARM64 native library. The disabled build omits
it. [Unit Tests/session_button](<../Unit Tests/session_button/>) tests the unchanged
button lifecycle against GPIO23 input expectations. [Unit Tests/leds/hub](<../Unit Tests/leds/hub/>)
tests production state changes, changed-frame suppression, blackout, initialization
failure and LED-fault isolation from the original button loop. The standalone LED
fixture tests shared waveform/buffer behavior with synthetic/manual states.
The opt-in actual GPIO instrumentation remains
`SessionButtonAndroidTest` (`gpioButtonCheck=true`, button released).

### Current acceptance — 2026-12-29

The preceding standalone checkpoint `2db3183` verified GPIO23 start/pause/resume/save
against a labeled synthetic session, and actual GPIO18 five-color/chase/manual-state
patterns and corrected blackout. Its detailed evidence stays in the fixture READMEs.
The production update preserves existing accounts and local recordings and uses
actual hub state rather than those manual controls. Integrated idle/off, Wi-Fi/green,
Recording/green and Paused/orange have been confirmed by the operator.
A real session reached Firestore with an end timestamp and **48 Atlas samples**;
it contained no HR samples, so HR continuity is not verified by this test.
Completed uploaded sessions are removed locally by the existing retention mechanism.
The corrected build passes 147 discovered hub tests (one optional skip, zero
failures/errors), debug/release/Android-test APK builds and lint. Four standalone
LED tests pass against the shared production waveform/native build too.

The final build and both root-owned ready hooks are now installed. GPIO23 reads
released HIGH with pull-up; GPIO18 SMI reports 125,000,003Hz under the hub UID.
The LED hook was invoked twice: first preparation succeeded, and the second
validated/reused the same-boot setup. This verifies hook execution/idempotence,
not an actual reboot. App files/account preferences and recordings were backed
up before updates; no local data was discarded. The operator confirmed long-press
save/red before the final reinstall, and open-session/pending counts were zero.

Runtime inspection found the Activity cancelling a requested sensor foreground
service before Android delivered its startup callback. Earlier foreground
promotion alone did not fix that race. The Activity now leaves shutdown to the
service's existing state-check tick, which runs after foreground entry. The final
cold launch stayed in one process with phone, button and sensor services all
foreground and no new crash/hardware error in its process log. That startup-race
checkpoint's installed APK SHA256 matched its tested artifact:
`44ee29adb5d3d890909d37a7da4565a08eaf0bd0c12c8b7cdcc2229ec894f401`.
The 147-test/build/lint checks above also pass after this minimal correction.

The final build also passed the controlled physical flow with glasses off:
start/green → pause/orange → resume/green → four-second save/red → new
session/green → four-second save/red. Local snapshots proved resume retained
the same UUID and original start time (`paused` sequence1 → `recording`
sequence2). The trace contained exactly SHORT, SHORT, SHORT, LONG, SHORT, LONG;
neither long release generated another action. Firestore contains both ended
sessions with distinct IDs and 231/15 real Atlas samples respectively. No HR
samples were present. The same app process stayed alive through the entire flow
without a new crash or button/LED error; local open-session and pending-upload
counts returned to zero. The operator left the final session LED red and idle.

HR/coach-view continuity while blinking, actual sensor-LED disconnect/reconnect,
Wi-Fi association loss/reconnect, actual reboot ordering and storage/GPIO fault
injection remain separate acceptance checks until recorded.

### Orange attempts and Wi-Fi upload buffer — 2026-12-29

The latest color-policy build is installed, with matching host/Pi APK SHA256
`e50e9767ab6f49eae83c826ed06a995b59f5487735321539104d514a78113353`.
149 hub tests were discovered (one optional skip, zero failures/errors); five
standalone LED tests, debug/release APK builds and lint pass. Coverage includes
orange/off attempts, Wi-Fi status precedence, unknown/read-failure behavior,
all-owner held/retrying queue contents, reopen persistence, acknowledgments and
excluding synthetic recordings from the upload-buffer indication.

The operator confirmed searching LEDs blink orange and connected/empty Wi-Fi is
green. An explicitly approved bench fault temporarily rejected only the hub UID's
IPv4/IPv6 traffic, with a two-minute automatic restoration watchdog. Radio
association and ADB stayed available. A short **real LIVE** recording was saved;
the durable live queue contained seven records and the operator confirmed solid
orange Wi-Fi after saving. No fake LIVE rows were inserted.

After manually restoring network access, both temporary test chains were verified
absent. The durable queue drained to zero and the operator confirmed green Wi-Fi.
Firestore contains the same ended session with five real Atlas samples. The app
process stayed unchanged and logged no runtime/pixel-driver error. It was left
idle with zero open sessions/pending live uploads; no persistent network policy,
recording lifecycle or upload/retry behavior was changed by this feature.

### Historical native Android evaluation — 2026-12-27

The original opt-in `nativePhysicalProbe=true` remains debug-only/read-only and
never enables a writing driver. Pinned upstream source/license metadata lives in
`main/native/rpi_ws281x/UPSTREAM.md` and packaged notices. The source compiled for
Android before the Pi was available. Subsequent installed-image inspection and
standalone output supersede that earlier unknown-runtime status; refer to the
linked fixture inventory rather than assuming raw PWM access is now supported.

### Historical GPIO17 acceptance — 2026-12-28

On the previous wiring, the existing button lifecycle physically passed
start/pause/resume/same UUID/save/new UUID, long-release consumption, glasses-off
operation and display-asleep control. Real Atlas and HR samples reached the coach
and Firestore; open-session and pending counts returned to zero. These results
establish the existing lifecycle, not a physical verification of the new GPIO23
input or the LED concurrency introduced in this checkpoint.
