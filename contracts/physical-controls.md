# Controller button and five status pixels

Status (2026-12-28): the GPIO17 **button-only** driver, shared session controls,
50 ms debounce and foreground/wake lifetime are implemented. On the installed
emteria 14.16.0 / Android14 / Pi4, input direction, internal pull-up, released HIGH,
pressed LOW and actual app-domain read access are verified. Physical session
acceptance is recorded below. **No LED driver/output is enabled; GPIO18 is untouched.**
Earlier read-only/native evaluations below remain historical evidence for pixels.

This document owns this hardware boundary. The existing
[recording contract](controller-integration.md) owns persistence and upload.

## Implemented behavior

A normally open button is active-low. The driver must enable its internal pull-up.
`SessionButton` samples monotonic time, debounces both edges for 50 ms, then emits
DOWN and exactly one SHORT or LONG. SHORT is handled on debounced release. LONG
fires at 1,500 ms and consumes release; a release first observed at the threshold
also counts as LONG. Startup with the button held, read failure and backward time
require a stable release before rearming. Durations use the observed edge time,
excluding release debounce. Polling cadence introduces measurement quantization;
physical timing must be checked on the Pi.

SHORT starts a new session while idle/saved, pauses while recording, and resumes
the same paused session. LONG does nothing while idle/saved and ends/saves a
recording or paused session. Both routes invoke the existing SessionController
start/pause/resume/stop methods used by glasses gestures. A glasses action or
account/equipment change during a button hold consumes the stale button action.
A shared 350 ms guard suppresses adjacent session actions from different input
sources (glasses versus button); normal same-source gestures keep their existing
semantics. Busy recording, account handover and unfinished equipment setup block actions.
Missing glasses are not a prerequisite for recording.

| Pixel (default order) | Green | Blinking green/off | Red | Other |
| --- | --- | --- | --- | --- |
| Maverick | Bridge reports connected | SDK connecting, scanning or queued retry | No connection or attempt | Disabled glasses stay red |
| Atlas | BLE reports connected | Scanning, connecting or queued retry | No connection or attempt | Data freshness is separate |
| HRM | BLE reports connected | Scanning, connecting or queued retry | No connection or attempt | Data freshness is separate |
| Wi-Fi | Android reports Wi-Fi transport association | Radio enabling or observed supplicant scan/authentication/association | Unconnected with no observed attempt | Internet validation is not needed for green |
| Session | Recording | — | End transaction succeeded locally | Paused: orange; startup: off |

Device states are independent, not inferred from the presence of measurements or
UI prose. Connection status may precede service subscription/data readiness.
Wi-Fi green does not promise backend reachability or coach delivery. Session red
is latched in memory after the recording worker acknowledges the durable end
transaction, remains until a new session starts, and resets to off on app restart.
Save failure never creates a red indication. HUD-only previews never claim a
successful disk save.

`PhysicalControlLoop` owns serial reads and pixel writes; `AndroidPhysicalControls`
uses its own 10 ms scheduled worker. The future indicator mode also uses a
250 ms main-thread status snapshot; button-only attachment skips that snapshot.
Only changed frames are written. Blinking uses monotonic phase (500 ms per half
period), with no sleep in sampling, recording or networking. Main-thread input
callbacks use a generation guard. An I/O error attempts to clear pixels, closes
the driver and requires explicit reattachment, cancelling the held press. A
hardware write failure cannot guarantee that already-latched pixels turned off.

The host starts existing equipment monitoring on attachment, so available HR and
Atlas adapters can run without the Pi Activity or glasses. Live samples retain
the existing session ownership, local outbox and server retry behavior. The
current tests use synthetic inputs; physical coach delivery remains pending.

## Hardware boundary and configuration

Proposed wiring for user-confirmed WS2812B pixels, **pending pin-usage and electrical verification**:

- Five 5 V WS2812B/NeoPixel pixels, DIN at pixel 1; default order glasses,
  Atlas, HR, Wi-Fi, session.
- BCM18 / physical 12 → 74AHCT125 level shifter → 330 ohm series resistor → DIN.
- Regulated 5 V LED supply, common Pi ground; button between BCM17 / physical 11
  and ground, with internal pull-up enabled. Keep 5 V off the Pi GPIO input.
- Confirm shifter supply/enable wiring, chain voltage, RGB/GRB byte order and
  suitable current budget from the actual components before powering them.

Build options (all are public settings): `-PphysicalButtonBcm=17`,
`-PphysicalPixelsBcm=18`, `-PphysicalLongPressMillis=1500`,
`-PphysicalButtonEnabled=true` (default false), `-PphysicalDebounceMillis=50`,
`-PphysicalPixelOrder=GLASSES,ATLAS,HR,WIFI,SESSION`.
`PhysicalControlsConfig` additionally configures debounce and blink period.
Validation rejects duplicate pins, invalid GPIO numbers and missing/duplicate
pixel roles. A configurable GPIO number is not proof that the image supports
WS2812 output on that pin.

`PhysicalIo` is the driver boundary. `SysfsSessionButton` implements its button
read/open/close path and leaves pixel calls inert. A future combined driver can
add verified pixel output without changing the session button decoder. Input
reads are serialized on the worker and fail explicitly; closing resets the
held-press state. The app itself does not run a root command or change pin modes.
The separately installed administrative provisioning script owns input/pull-up
configuration and per-pin permissions, as described below. The application remains
Android directly on Pi; no separate sensor bridge is introduced.

[Emteria](https://emteria.com/lp/raspberry-pi-imager-android) documents Linux GPIO
access and controlled privileged access. It does not establish this installed
image's application permissions or WS2812 support. A possible native PWM/DMA
implementation, [rpi_ws281x](https://github.com/jgarff/rpi_ws281x), documents
peripheral/pin restrictions and PWM audio conflicts. It now compiles in the
opt-in debug evaluation, with no hardware initialization entry point. First inspect the actual kernel, GPIO interfaces,
permissions and pin consumers. Pixel output still requires a verified hardware-writing adapter. The button
uses the file interface and foreground/wake service described below; JNI is not
needed for this input path. Any privileged image configuration needs a
concrete review; do not reset/reflash or weaken device-wide permissions as a
fallback.

The supplied Technion SharePoint reference could not be read from this session;
it is not evidence of the installed LED type.

## GPIO17 input implementation and provisioning

The installed kernel exposes GPIO sysfs (`CONFIG_GPIO_SYSFS=y`) and character
devices, but `/dev/gpiochip0` is root-only. Device-owner status does not grant
hardware permissions. We use the narrowly scoped sysfs setup documented by
[Emteria](https://emteria.com/kb/device-configuration-style-initd-scripts), with
the installed `raspi-gpio` utility for Pi4 pull-up configuration/verification.
It operates on a pin only after kernel ownership and mux availability are checked;
this utility bypasses kernel configuration and must never be used on an occupied
peripheral pin. There is no `/dev/mem` dependency and no native GPIO library in this
button driver.

[`provision-session-button.sh`](../raspberry_pi_hub/tools/provision-session-button.sh)
runs as root through the installed emteria `sushell`, separately from the app:

1. Resolve the unique `pinctrl-bcm2711` chip and current sysfs base; BCM17 maps to
   **GPIO529 on this image**, not `/sys/class/gpio/gpio17`.
2. Refuse an occupied mux/line or an unrelated existing export. Export the input
   through the kernel, establishing sysfs ownership before setting bias.
3. Set input and pull-up, then require `raspi-gpio get` to report
   `fsel=0 func=INPUT pull=UP`. A failed new setup releases its export and restores
   the earlier pull configuration.
4. Write root-owned readiness/configuration metadata under
   `/data/misc/aerovision-button/`. Grant the installed AeroVision UID read access
   only to this pin's `value` file (0400). Direction, export/unexport, GPIO chips,
   gpiomem and other pins keep their existing permissions.

The script accepts a BCM argument; its stored `bcm` selects that pin on later
boot invocation. Keep the app's `physicalButtonBcm` build setting in agreement.
Stop the app/recording before reprovisioning. Changing/reinstalling under a new
Android UID needs deliberate reprovisioning; do not broaden permissions to hide
an ownership mismatch. Configuration is Pi4-specific and refuses other chips.

Bench provisioning/install commands (substitute the current ADB connection):

```sh
adb -s "$PI" push raspberry_pi_hub/tools/provision-session-button.sh /data/local/tmp/aerovision-provision-button.sh
adb -s "$PI" shell 'sushell -c "sh /data/local/tmp/aerovision-provision-button.sh 17"'
```

The reviewed script was also installed root-owned/executable at
`/data/init.d/60-aerovision-session-button.sh`, using emteria's documented `ready`
trigger. No root-policy, SELinux, global device-node permission, kernel or image
change was made. The existing SuShell policy permitted the setup command. Actual
post-reboot execution remains a separate verification; do not infer it from
copying a boot script. Never reuse a command against an unrelated Pi/pin blindly.

`SysfsSessionButton` checks the chip mapping, readiness marker and input direction,
then holds a read-only value handle. It never exports/unexports a line, requests
root, drives a pin, or opens GPIO18. Invalid levels or read failures close the
input and cancel a held gesture. `AeroVisionButton` Logcat errors explain access,
input or service failures; the foreground notification shows availability. Reopen
AeroVision after fixing provisioning to retry. These technical logs remain local
Logcat, not Firestore system logs.

`SessionButtonService` owns the dedicated input worker and a partial wake lock
with a bounded ten-minute lease renewed every nine minutes. It uses the existing
connected-device foreground permissions; it is private, survives leaving the
Activity, and is enabled only in button-enabled builds. App launch and the boot
receiver request it; service recreation rearms only after stable release and
never starts/resumes a recording automatically. A latched input failure releases
the wake lease; sensor/session handling continues through existing controls.

## Local evidence and physical acceptance (2026-12-28)

The button unit tests now live under [Unit Tests/session_button](<../Unit Tests/session_button/>),
registered by the hub Gradle test source set; the actual GPIO check remains an
Android instrumentation test. The original button checkpoint JVM suite discovers 141 tests, with one optional integration test skipped and
zero failures/errors; debug, release and Android test APK builds pass. Synthetic
checks cover bounce, configurable duration/default debounce, long-release
consumption, held startup/reset, account changes, cross-source collisions,
start/pause/resume/save/new ID, failed saves retaining prior data, partial sensor
capture, read faults and per-pin filesystem checks. Existing indicator mapping
tests remain synthetic and do not establish LED output.

Actual Pi: the normal app initially lacked GPIO access. Provisioning establishes
BCM17 input/pull-up, released HIGH, physically held LOW and exclusive sysfs line
ownership. `/dev/gpiochip0` remains root0600; only GPIO529/value becomes app0400.
The opt-in `SessionButtonAndroidTest` (`gpioButtonCheck=true`, button released)
passes in the actual app domain. Installation followed a stopped-session/private
backup guard; the foreground button and live sensor services run. User confirmed
the glasses are off. The first physical short press created a new LIVE session;
real Atlas and HR samples were observed locally and in that session's Firestore
subcollections, with matching owner. The user confirmed both streams updating in
the coach Live view. Extra unprompted user inputs initially changed the comparison
session; the user confirmed those inputs, and a controlled paused-session baseline
was established before checking resume.

Controlled physical checks passed: Paused UI/open session; short-press resume with
the same session UUID/start time and subsequent real samples; four-second hold
while recording saves once (one LONG, no SHORT on release); next short press starts
a fresh UUID. With the Pi display asleep and glasses still off, a short press then
a four-second hold saved the new session from Paused. Exactly the expected inputs
were logged, both cloud streams were retained, and local open-session/pending
counts returned to zero. The display was restored afterward. Both button and
sensor partial wake locks were observed while asleep; no latency bound is claimed.
GPIO18 remained mux/GPIO unclaimed throughout.

Remaining checks include an actual reboot (boot provisioning, permissions and
held-input rearming), deliberate GPIO read failure,
simultaneous physical/glasses commands, storage/save fault injection and measured
telemetry/control latency under load. Software tests are not substitutes for
those physical or fault-injection results. LED hardware/timing checks remain in
the historical native evaluation below and are outside this button phase.

## Native Android evaluation (2026-12-27)

The Pi is not present. **Its installed emteria release, kernel, GPIO permissions,
GPIO17/18 availability and PWM/DMA/SPI compatibility have not been inspected.**
No installed-image failure is inferred from upstream requirements. Old Android
bench observations are not substituted for a current hardware inventory.

Upstream rpi_ws281x revision `1ecd80b800cbd2664e1781ce616b06762fee677a` is pinned
under `main/native/rpi_ws281x/`, with its original source licenses and packaged
file-specific notices. Its C sources compile unmodified with Android NDK
28.2.13676358 / API 30 for ARM64, and link into an Android JNI shared library.
The probe/CLI use a private statically linked C++ runtime and 16 KiB ELF load
alignment. Building this code establishes compile/link compatibility only;
loading JNI and hardware output have not been tested on Android.

`-PnativePhysicalProbe=true` adds a **debug-only read-only probe**, not a pixel or
button driver. Release APKs contain no probe. `NativePhysicalProbe.inspect()`
is the sole JNI entry point: it reads selected public build properties, uname,
UID/SELinux/capability metadata, upstream model detection, read-open errors for
hardware nodes and GPIO chip/line-info ioctls. GPIO v2 query failure is reported
with a v1 metadata fallback. It never requests a GPIO line, changes a pull-up,
maps physical memory, initializes PWM/DMA or calls upstream init/render. A
successful read-open does not prove write or mmap authority. GPIO offsets are
reported alongside chip labels; they are not assumed to equal global BCM IDs.

Build with the existing Firebase/managed-Wi-Fi options and add
`-PnativePhysicalProbe=true assembleDebug assembleDebugAndroidTest`.
The Gradle variant API generates the library under
`build/physicalProbe/jniLibs/arm64-v8a/`. A separately runnable, read-only
`build/physicalProbe/aerovision-physical-probe` is built too. Manual compilation:

```sh
raspberry_pi_hub/tools/build-physical-probe.sh <NDK-directory> <output-directory>
```

For a stopped, backed-up Pi, first capture shell-domain discovery without root
or configuration changes:

```sh
raspberry_pi_hub/tools/inspect-physical-hardware.sh <adb-executable> <device-serial> > <private-report-file>
```

After installing the matching debug/test APKs, capture the app's actual UID and
SELinux domain (a shell/root result does not establish app access):

```sh
adb -s <device-serial> shell am instrument -w -e physicalProbe true \
  -e class org.aerovision.hub.PhysicalHardwareProbeTest \
  org.aerovision.hub.test/androidx.test.runner.AndroidJUnitRunner
```

The native report is in app-private `files/physical-hardware-probe.txt` and the
`AeroVisionPhysicalProbe` log tag. The instrumentation case skips unless explicitly
requested. No root, su prompt, account change, image update or GPIO enable is
performed by these tools. Missing debugfs access is unknown ownership, not a free
pin or DMA channel. Supplement evidence with supported emteria access only after
reviewing the exact installed version and policy.

### Source findings to verify against the Pi

| Candidate | Required evidence before use | Current status |
| --- | --- | --- |
| GPIO18 / PWM0 + DMA | Upstream detects actual Pi4 revision; `/dev/vcio` mailbox and `/dev/mem` mmap authority in the app; available DMA channel; no PWM0/audio/PCM-clock pin consumer | Native compile succeeds; runtime unknown |
| GPIO17 button | BCM-to-chip mapping, line unclaimed, GPIO character-device request support, internal bias pull-up supported and applied | Metadata probe prepared; request/read not enabled |
| SPI0 `/dev/spidev0.0` | Kernel spidev support, SELinux/read-write ioctl permission, available SPI bus and stable encoded waveform timing | Source supports it; installed interface unknown; would require GPIO10 DIN wiring approval |
| PCM | Available PCM peripheral and GPIO21 output, no I2S/audio conflict | Source candidate only; no wiring change selected |

Upstream's PWM path maps memory and uses mailbox allocation. Its GPIO setup
bypasses character-device line ownership: an eventual writing adapter must claim
and validate resources as well as check pinctrl/PWM/DMA consumers. Ordinary PWM
sysfs duty-cycle control alone does not encode a WS2812 pixel stream. Neither
Java GPIO bit-banging nor a change to SPI wiring is an automatic fallback.

Upstream has unbounded register/clock/DMA wait loops in `ws2811.c` and a fallback
that creates a mailbox node when `/dev/vcio` cannot open. These are concrete
**source-level integration limitations**, not observed Pi failures. A production
writing adapter must use bounded hardware waits, explicit existing-device access
and complete cleanup/ownership handling. None of these upstream writing paths is
reachable through the current Java probe. Do not simply expose init/render as a
session JNI method or select a guessed DMA channel.

### Minimal hardware acceptance before session integration

Once the inventory and approved adapter establish compatible resources, run a
separate bench mode with no active session and reduced brightness. First display
five distinct pixels: red, green, blue, orange, white. Then blink one indexed
pixel at a time while the other four hold their colors, verifying index order,
GRB encoding and independence. Measure/observe the waveform and stability under
CPU/BLE/Wi-Fi load; record driver errors and timings. Verify GPIO17 high/low and
pull-up independently. **This write test has not run and its writing adapter is
not yet implemented.** Only after that result passes should the existing
`PhysicalIo` host be attached to session/connection state, with foreground/wake
lifetime verified. A failure report must distinguish a missing kernel interface,
DAC/memory/SELinux denial, resource conflict, unsupported revision and an actual
timing error; compile success is none of those runtime results.

## Installed Pi inspection (2026-12-28)

Read-only inspection on the actual Pi establishes the following, superseding the
previously unknown inventory. The LEDs/button were not present; no pins were
requested or driven.

- Android14/API34, build incremental14.16.0, ARM64, kernel
  `6.12.38-g3e660d3675b5-ab14043575-v8`. Upstream hardware detection identifies
  Pi4 ModelB,4GB,v1.2. SELinux reports permissive; the app still has no effective
  Linux capabilities and runs as an ordinary untrusted app (device-owner status
  does not grant Linux hardware access).
- GPIO chip0 is `pinctrl-bcm2711`,58lines, sysfs base512. Thus BCM17/18 correspond
  to offsets17/18 (legacy global numbers529/530), not sysfs GPIO17/18. Pinctrl
  reports both mux and GPIO consumers unclaimed, currently GPIO inputs. This is
  inspection-time availability, not an atomic claim or pull-up verification.
- `/dev/gpiochip0`, `/dev/gpiochip1`, `/dev/gpiomem` and `/dev/vcio` are root-owned
  mode0600. The actual app's JNI read-open calls fail with errno13/EACCES for all
  four. GPIO character-device APIs are compiled in (`CONFIG_GPIO_CDEV=y`, v1=y).
- `/dev/mem` is absent and **CONFIG_DEVMEM is not set**. This is a kernel-level
  blocker for unmodified upstream GPIO18 PWM/DMA initialization; changing file
  permissions or requesting SuShell alone cannot create a disabled kernel
  interface. `/dev/gpiomem` is not a replacement for PWM/clock/DMA register access.
- PWM kernel support is compiled in, but `/sys/class/pwm` contains no devices and
  the bcm2835-pwm driver has no bound device in its inspected directory. Broadcom
  Headphones is registered as an audio card (`CONFIG_SND_BCM2835=y`), so upstream
  PWM/audio compatibility must be resolved separately before any DMA output.
  The DMA summary reports allocated MMC and HDMI audio channels; no channel was
  selected, reserved or assumed safe from this summary alone.
- SPI master/bcm2835 support is built in; `CONFIG_SPI_SPIDEV=m` and
  `/vendor/lib/modules/spidev.ko` exist, but there are no SPI devices or
  `/dev/spidev*` nodes. `/boot` is not mounted at the usual Linux path. Do not
  apply RaspberryPiOS boot-edit commands to this Android image without locating
  its supported configuration mechanism.

The read-only JNI probe loaded and ran on Android. Its first execution exposed
an embedded NUL in the procfs SELinux label, truncating NewStringUTF output. The
report now strips NULs before crossing JNI, and instrumentation saves the report
before assertions. The corrected native probe, isolated encrypted-account test
and managed-Wi-Fi checks pass. This verifies inspection only, not output timing.

Supported direct-hardware investigation now has two concrete branches: (1) retain
GPIO18 with an appropriate reviewed kernel interface/configuration for safe
PWM/DMA access, resource ownership and bounded waits; or (2) enable the existing
SPI driver/device through supported emteria configuration and grant narrowly
scoped access, then use SPI-encoded WS2812 data. Branch2 requires data wiring to
GPIO10 and separate approval of that change. Both remain entirely on the Pi;
no external microcontroller is needed. GPIO17 input needs an approved narrow
character-device access path and actual bias/read checks when the button arrives.

`/vendor/bin/sushell` exists. [Emteria documents controlled root requests](https://emteria.com/kb/root-access-sushell),
but the installed root policy has not been changed or exercised by this bench.
[Emteria system-property configuration](https://emteria.com/kb/configuration-system-properties)
is version-dependent and does not by itself prove a supported SPI overlay switch
for this build. No boot/module/kernel, audio, root-policy or permission changes
were made. The five-color/blink test and writing adapter remain pending.

The [Emteria SPI discussion](https://forum.emteria.com/discussion/1194/enable-raspberry-pi-4b-spi-gpio-interface) specifically identifies manual spidev module loading and preserving boot customizations in config-overrides.txt. It concerns older Android13 images, so it is a candidate procedure, not proof for this14.16.0 installation. The installed spidev.ko provides a concrete starting point; locate the supported boot partition/override mechanism and review a backed-up configuration before any module/overlay activation. No such activation was performed today.
