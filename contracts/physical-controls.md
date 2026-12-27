# Controller button and five status pixels

Status (2026-12-27): shared session/button logic, indicator mapping, typed sensor
connection states, configurable pins/order and isolated Android I/O host are
implemented and locally tested. **No GPIO driver is bundled or attached. This
checkpoint does not yet operate the physical button or pixels.** The Pi is
unavailable until the next bench session. Pin ownership, Android permissions,
internal pull-up, WS2812 timing and electrical markings remain unverified.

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

Proposed wiring, **pending actual markings and pin-usage verification**:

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
peripheral/pin restrictions and PWM audio conflicts; it has not been selected,
bundled or tested here. First inspect the actual kernel, GPIO interfaces,
permissions and pin consumers. Driver implementation plus an Android foreground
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
