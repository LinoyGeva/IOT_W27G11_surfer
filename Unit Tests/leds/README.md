# Standalone five-pixel LED test

Separate Android app **`org.aerovision.ledtest`**. The preview and status selectors
use **manual/synthetic inputs**; there is no sensor, account, Firebase or hub
integration. Physical output uses the Pi's hardware SMI peripheral with
kernel-managed DMA, through JNI. There is no external microcontroller or
userspace GPIO timing loop.

## Build and automated checks

From the repository root, with the [hub SDK/JDK setup](../../raspberry_pi_hub/README.md):

```sh
"Unit Tests/leds/gradlew" --no-daemon assembleDebug testDebugUnitTest lintDebug
```

Requires SDK 36, JDK 17+ and Android NDK **28.2.13676358** under `ANDROID_HOME`
(defaults to this repository's ignored `local_data/android-sdk`). The wrapper
selects this independent project. Native builds support macOS/Linux hosts and
arm64 Android API30+. APK: `build/outputs/apk/debug/leds-tests-debug.apk`.

The fixture compiles the hub’s shared waveform/JNI sources, preserving a single
driver implementation. The fixture grants access only to its own UID and cannot
share `/dev/smi` with the running hub. Follow the
[hub contract](../../contracts/physical-controls.md) for production setup.

Five [automated tests](src/test/java/LedLogicTest.kt) cover independent mapping,
session colors, brightness/order/blinking, GRB pulse encoding/reset/alignment,
the connected Wi-Fi upload-buffer colors, and the delayed-kernel-buffer
regression that previously left LEDs on at Stop.

## Reviewed emteria interfaces

Bench image: Raspberry Pi 4 Model B 4GB v1.2, emteria **14.16.0**, Android14/API34,
arm64, kernel **`6.12.38-g3e660d3675b5-ab14043575-v8`**. SELinux was already
Permissive and was not changed. An enforcing image needs an appropriate policy;
this fixture does not weaken SELinux or grant the app general root access.

| Interface | Actual finding and decision |
| --- | --- |
| GPIO18 / GPIO23 | Initially unclaimed inputs; available for isolated tests |
| `rpi_ws281x` PWM/DMA | Pinned vendored sources compile/link for Android; init/render never called. `/dev/mem` absent, `CONFIG_DEVMEM` disabled, `/dev/vcio` root-only; raw PWM path is blocked |
| PWM sysfs | `CONFIG_PWM_BCM2835=y`, but no bound `/sys/class/pwm` device; this is not a WS2812 waveform interface by itself |
| SPI0 | `CONFIG_SPI_SPIDEV=m`, module installed, no configured spidev node. SPI0 MOSI is GPIO10, not the wired GPIO18 |
| SMI | Matching vendor `bcm2835_smi` and `bcm2835_smi_dev` modules installed; DT node disabled by default; configfs runtime overlays supported |
| DMA allocation | Kernel driver reserves a channel through DMAengine; no hardcoded channel. Observed SMI allocation `dma0chan1`, existing MMC and HDMI audio allocations unchanged |

The custom [overlay](../../raspberry_pi_hub/tools/gpio18-smi.dts) selects **GPIO18 ALT1 / SD10 only**.
Do not substitute the stock SMI overlay: it claims GPIO2–25, including button pins.
The helper verifies the reviewed kernel, unused pin, driver binding, actual clock
within 125MHz ±100ppm, DMA ownership and unchanged GPIO17/GPIO23 before granting
the test UID access to `/dev/smi`. A root-owned readiness marker gates native open.
No raw memory mapping, forced DMA channel, audio disablement or boot changes occur.

Sources: [SMI settings ABI](https://github.com/raspberrypi/linux/blob/rpi-6.12.y/include/linux/broadcom/bcm2835_smi.h),
[SMI driver](https://github.com/raspberrypi/linux/blob/rpi-6.12.y/drivers/misc/bcm2835_smi.c),
[character driver](https://github.com/raspberrypi/linux/blob/rpi-6.12.y/drivers/char/broadcom/bcm2835_smi_dev.c),
[stock overlay](https://github.com/raspberrypi/linux/blob/rpi-6.12.y/arch/arm/boot/dts/overlays/smi-overlay.dts).
These branches describe the reviewed ABI; another kernel requires revalidation.
The existing vendored `rpi_ws281x` revision/license is packaged in APK assets.

## Wiring and temporary setup

Five WS2812B pixels: **BCM18 / physical12 → first DIN**, +5V physical4,
GND physical6, shared ground. Confirm DIN rather than DOUT.
The actual bench wired GPIO18 directly to DIN and displayed the test patterns.
That does not establish electrical margin: for the intended 5V installation use
the proposed **74AHCT125 level shifter and 330Ω series resistor**. See
[Adafruit's Pi/NeoPixel wiring guidance](https://learn.adafruit.com/neopixels-on-raspberry-pi/raspberry-pi-wiring).
Never connect 5V to a Pi GPIO input.

Install `dtc` on the host (`brew install dtc` on macOS). With training recording
stopped, from the repository root, substituting `PI_ADDRESS`:

```sh
mkdir -p "Unit Tests/leds/build/overlay"
dtc -@ -I dts -O dtb -o "Unit Tests/leds/build/overlay/gpio18-smi.dtbo" raspberry_pi_hub/tools/gpio18-smi.dts
adb -s PI_ADDRESS install -r "Unit Tests/leds/build/outputs/apk/debug/leds-tests-debug.apk"
adb -s PI_ADDRESS push raspberry_pi_hub/tools/provision-status-pixels.sh /data/local/tmp/aerovision-provision-pixels.sh
adb -s PI_ADDRESS push "Unit Tests/leds/tools/smi-test.sh" /data/local/tmp/aerovision-smi-test.sh
adb -s PI_ADDRESS push "Unit Tests/leds/build/overlay/gpio18-smi.dtbo" /data/local/tmp/aerovision-gpio18-smi.dtbo
adb -s PI_ADDRESS shell 'sushell -c "sh /data/local/tmp/aerovision-smi-test.sh check"'
adb -s PI_ADDRESS shell 'sushell -c "sh /data/local/tmp/aerovision-smi-test.sh prepare"'
adb -s PI_ADDRESS shell "am start -n org.aerovision.ledtest/.TestActivity --es pattern 'Five colors' --ez auto_output true --ei brightness 32"
```

Without preparation, open the app for a screen preview/read-only report. The
explicit hardware Start reports an actionable error instead of pretending the
preview is physical output. Preparation is temporary, with no init.d entry.

## Patterns and configuration

- **Five colors:** red → green → blue → white → orange from the DIN end.
- **Chase:** one orange pixel moves along all five, others off.
- **Roles:** manual selectors, defaults in physical order GLASSES, ATLAS, HR,
  WIFI, SESSION. Each link: green connected; orange/off searching; red disconnected.
  Check **Pending uploads (synthetic buffer)** to make connected Wi-Fi solid
  orange; uncheck to return it to green. Searching/disconnected states override
  that buffer indication.
  Session: off idle, green recording, orange paused, latched red saved.

Brightness defaults to **32/255**, adjustable by slider or `--ei brightness 32`.
Intent extras: `--el blink_ms 500` (half-period), `--es color_order GRB`,
`--es pixel_order GLASSES,ATLAS,HR,WIFI,SESSION`, `--ei cycles 20`.
The native path can encode GPIO8–23, but the provided preparation/overlay supports
**GPIO18 only**; any other pin requires a separately reviewed overlay and resource
check. The app rejects a mismatch with the preparation marker.

At the nominal 125MHz clock, 20 cycles/sample and eight samples/bit give 1.28µs
per bit, nominal zero-high 320ns and one-high 800ns, with ≥400µs reset on either
side. These are programmed timings, not oscilloscope measurements.

The reviewed character driver completes a DMA transfer **before copying the new
userspace frame into its bounce buffer**. `deliverSmiFrame` therefore primes then
transmits the same frame twice. This also flushes the all-black Stop frame.
Native writes are serialized on a worker with a reset/drain margin; kernel
hardware controls pulse timing. The UI thread does not time GPIO edges.
Changing the kernel driver requires rechecking this buffer protocol.

## Stop and release

Press **Stop physical output** and confirm all five actual pixels are off. The
screen keeps previewing synthetic inputs; its rectangles may remain colored.
Backgrounding the app also queues blackout/close. A force-stop or power loss
cannot run application cleanup, so do not rely on those to black out latched LEDs.

Then release only the fixture's temporary resources:

```sh
adb -s PI_ADDRESS shell 'sushell -c "sh /data/local/tmp/aerovision-smi-test.sh release"'
```

This stops only the LED test package, removes its overlay, unloads only its SMI
modules, removes readiness and restores GPIO18's original input bias. It refuses
to force-unload busy modules. Kernel clock programming can remain at the requested
rate while disabled; no boot setting persists. The kernel emits overlay-removal
memory-leak warnings for modified live properties, so this runtime technique is a
bench limitation; avoid repeatedly removing/reapplying live overlays.

## Bench evidence — 2026-12-29 host date

On the image above, alongside the unchanged hub at `30dffeb`, JNI loaded under
the separate app UID; `/dev/smi` settings readback and writes succeeded. The
measured SMI clock was **125,000,003Hz**. GPIO18 became SD10; GPIO17/GPIO23 retained
their configurations and existing MMC/HDMI DMA clients remained assigned.
The first preparation rejected the 3Hz rounding and rolled back successfully;
the reviewed tolerance allowed the next preparation.

The operator confirmed all five actual colors, a stable five-pixel chase, and
green/blinking-green/red/green/orange manual statuses. Changing the synthetic
session to SAVED kept it red while Atlas continued blinking. Initial Stop left
lit pixels latched, revealing the kernel's delayed-buffer behavior. The flush
regression test passes, and the operator confirmed all five physical LEDs turned
off after installing the correction and repeating the color → Stop sequence.
After release, missing preparation produced the expected preview-only error
without a crash. GPIO18/GPIO23 returned to their original input/pull-down states;
the SMI device, overlay and DMA reservation were removed. The unchanged production
database matched its pre-test copy byte-for-byte.

APK build, four automated tests and lint pass. Scope excludes real connection
events, production session controls, streaming while blinking, long-duration
stress, electrical/waveform measurements and an enforcing-SELinux image. Verify
those before integrating the driver into the hub.

Hub-specific mapping/failure-isolation tests live in [`hub/`](hub/) and run in the
main hub’s Gradle test source set, not this standalone app. The earlier bench
evidence above describes commit `2db3183`; current production integration
evidence is maintained in the [hardware contract](../../contracts/physical-controls.md).
