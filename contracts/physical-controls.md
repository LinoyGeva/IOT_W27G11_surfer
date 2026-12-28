# Controller button and five status pixels

Status (2026-12-27): shared session/button logic, indicator mapping, typed sensor
connection states, configurable pins/order and isolated Android I/O host are
implemented and locally tested. **No hardware output path is enabled or attached. This
checkpoint does not yet operate the physical button or pixels.** The optional
read-only native evaluation described below bundles upstream code only in a debug APK. The Pi is
unavailable until the next bench session. Pin ownership, Android permissions,
internal pull-up and WS2812 timing remain unverified. The user confirmed WS2812B pixels.

This document owns this hardware boundary. The existing
[recording contract](controller-integration.md) owns persistence and upload.

## Implemented behavior

A normally open button is active-low. The driver must enable its internal pull-up.
`SessionButton` samples monotonic time, debounces both edges for 35 ms, then emits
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
Busy recording, account handover and unfinished equipment setup block actions.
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
uses its own 10 ms scheduled worker and a 250 ms main-thread status snapshot.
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
`-PphysicalPixelOrder=GLASSES,ATLAS,HR,WIFI,SESSION`.
`PhysicalControlsConfig` additionally configures debounce and blink period.
Validation rejects duplicate pins, invalid GPIO numbers and missing/duplicate
pixel roles. A configurable GPIO number is not proof that the image supports
WS2812 output on that pin.

`PhysicalIo` is the driver boundary: open must exclusively claim verified pins,
configure input/pull-up, and initialize timing-correct pixel output; reads/writes
must be bounded and fail explicitly. Close releases its own resources. There is
no shell root command, sysfs export, OS policy change, bit-banging, automatically
loaded native driver or hardware enable flag in this checkpoint. The application
remains Android directly on Pi; no separate Linux sensor bridge is introduced.

[Emteria](https://emteria.com/lp/raspberry-pi-imager-android) documents Linux GPIO
access and controlled privileged access. It does not establish this installed
image's application permissions or WS2812 support. A possible native PWM/DMA
implementation, [rpi_ws281x](https://github.com/jgarff/rpi_ws281x), documents
peripheral/pin restrictions and PWM audio conflicts. It now compiles in the
opt-in debug evaluation, with no hardware initialization entry point. First inspect the actual kernel, GPIO interfaces,
permissions and pin consumers. A hardware-writing JNI adapter plus an Android foreground
service/wake policy for continuous hardware input are still required before
standalone physical operation. Any privileged image configuration needs a
concrete review; do not reset/reflash or weaken device-wide permissions as a
fallback.

The supplied Technion SharePoint reference could not be read from this session;
it is not evidence of the installed LED type.

## Local evidence and next bench

Ten synthetic PhysicalControlsTest cases cover debounce/bounce, threshold and
release consumption, boot-held/reset behavior, shared glasses/button ownership,
account-switch suppression, start/pause/resume/save/new-session flow, failed and
pending saves, partial sensor capture, independent colors/remapping and I/O
failure cleanup. The full Android unit suite and debug/release/test APK builds
are run for this checkpoint. These results do not verify GPIO or coach delivery.

For the next bench, record the installed APK/commit, image/kernel/ABI and component
markings before changes. Back up local records and leave recording stopped.

1. Read-only inspection: GPIO chip/line access, pinctrl consumers, BCM17/18 use,
   PWM/audio ownership, available native interfaces and app SELinux/permissions.
   Confirm electrical wiring and choose/implement the driver from that evidence.
2. Verify pulled-up idle/high and pressed/low, one action per bouncing press,
   observed 1.5 s threshold, no release action after LONG, held-at-boot safety,
   and operation with the Pi screen inactive. Verify foreground lifetime/wake
   behavior and failure cleanup before exposing rider controls.
3. With glasses physically disconnected and at least one available sensor:
   start → pause → resume (same session ID/start time) → save (red only after
   local success) → start (new ID). Also save directly while recording.
4. Verify each source separately: disconnected red, scanning/retry blink,
   connected green; preserve the others through each interruption.
5. Verify Wi-Fi off/unconnected red, actual scan/reconnect blink, network
   association green, including a network without internet. Start offline,
   reconnect later and verify outbox upload retains session/owner IDs.
6. Confirm real available samples reach coach while recording with internet and
   backend reachable; no samples during pause. Verify a network interruption
   leaves the recording running. Record measured timing, observations and any
   failures rather than describing synthetic tests as hardware acceptance.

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
