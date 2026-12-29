# Standalone GPIO button test

An isolated Android app (`org.aerovision.buttontest`) for the emteria Pi 4.
This phase tests real GPIO input against a **synthetic** session and sample counter.
It does not control the hub, connect sensors or upload to Firebase. The production GPIO23 integration reuses the original hub button lifecycle; see
the [hardware contract](../../contracts/physical-controls.md).

## Build and automated checks

From the repository root, with the [hub SDK/JDK setup](../../raspberry_pi_hub/README.md):

```sh
"Unit Tests/button/gradlew" --no-daemon assembleDebug testDebugUnitTest lintDebug
```

The wrapper delegates to the repository's Android Gradle wrapper while selecting
this independent project. It requires SDK 36 and JDK 17 or newer. Output:
`build/outputs/apk/debug/button-tests-debug.apk` relative to this directory.

[ButtonLogicTest.kt](src/test/java/ButtonLogicTest.kt) contains six tests for
debounce, short/long boundaries, consuming release, held startup/reset/backward
time, demo identity/counter/save failure, and synthetic sysfs permission markers.

## Wiring and temporary preparation

Normally open switch: **BCM23 / physical pin 16 → switch → GND / physical pin 14**.
Released is HIGH; pressed is LOW. The helper enables the internal pull-up.
Never apply 5 V to a GPIO input.

With the button released and training recording stopped, substitute the actual
ADB connection address for `PI_ADDRESS`:

```sh
adb -s PI_ADDRESS install -r "Unit Tests/button/build/outputs/apk/debug/button-tests-debug.apk"
adb -s PI_ADDRESS push "Unit Tests/button/tools/gpio-test.sh" /data/local/tmp/aerovision-button-test.sh
adb -s PI_ADDRESS shell 'sushell -c "sh /data/local/tmp/aerovision-button-test.sh prepare 23"'
adb -s PI_ADDRESS shell am start -n org.aerovision.buttontest/.TestActivity --ez auto_start true
```

The helper resolves the `pinctrl-bcm2711` kernel base instead of assuming a
global GPIO number. It refuses an occupied/exported pin belonging to another
owner, verifies input/pull-up, and grants **read-only access to that pin's value
only** to the fixture UID. The app itself needs no root permission. Readiness
state is root-owned under `/data/misc/aerovision-button-test`; this is temporary,
with no init.d installation or production configuration changes.

## Test flow and configuration

Press **Start GPIO test** if auto-start was omitted. Wait for HIGH/released.

1. Short press: RECORDING, a new demo UUID and increasing synthetic counter.
2. Short press: PAUSED; UUID/counter stay unchanged.
3. Short press: RECORDING, same UUID and counter continues.
4. Hold four seconds: SAVED once at the threshold; release causes no action.
5. Short press: RECORDING with a different UUID and reset counter.
6. Pause, then hold: SAVED once from PAUSED too.

The initial long threshold is **1500 ms**, debounce **50 ms**, polling **10 ms**.
All timing uses `SystemClock.elapsedRealtime()`. Starting while held waits for a
stable release. Intent extras allow `--ei bcm 23`, `--el debounce_ms 50` and
`--el long_press_ms 1500`; use the same BCM in the root preparation command.
The helper refuses GPIO18, reserved for the LED fixture, and any occupied pin.

Only successful `AtomicFile` completion changes the demo to SAVED. The last
completed demo is `files/last-demo-session.json`, tagged
`synthetic_session_from_real_gpio`; it contains only a demo ID and fake counter.
An I/O failure keeps the demo ID/counter in PAUSED while the test remains open.
Stopping/backgrounding closes the GPIO reader and discards the current in-memory
demo; a fresh Start begins a new test. This is not training-session recovery.

```sh
adb -s PI_ADDRESS logcat -s AeroVisionButtonTest:I AndroidRuntime:E
adb -s PI_ADDRESS shell run-as org.aerovision.buttontest cat files/last-demo-session.json
```

After stopping the test, release the temporary GPIO ownership:

```sh
adb -s PI_ADDRESS shell am force-stop org.aerovision.buttontest
adb -s PI_ADDRESS shell 'sushell -c "sh /data/local/tmp/aerovision-button-test.sh release 23"'
```

This unexports only the fixture-owned input and restores its previous pull.
Repeat preparation after reboot or reinstall if the package UID changes.

## Bench evidence — 2026-12-29 host date

Tested on Raspberry Pi 4, emteria 14.16.0 / Android 14, kernel
`6.12.38-g3e660d3675b5-ab14043575-v8`, alongside the unchanged hub at `30dffeb`.
GPIO23 resolved to sysfs 535, input/pull-up; released HIGH verified directly.
The operator confirmed start → pause → resume with the same demo ID/counter,
four-second save with no release action, a new demo ID after saving, and save
from PAUSED. The real-GPIO trace contained exactly the prompted short/long events;
the fixture's synthetic JSON save was read back. Six automated tests, APK build
and Android lint passed. Releasing the fixture restored GPIO23's original
input/pull-down state; starting it without preparation reported an error safely.
The production database matched its pre-test copy byte-for-byte. This evidence
does not verify the production session
lifecycle or sensor streaming through GPIO23; see the contract for integration evidence.
