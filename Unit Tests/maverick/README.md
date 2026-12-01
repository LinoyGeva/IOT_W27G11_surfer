# Maverick hardware tests

Three independent tests on Raspberry Pi 4 running ARM64 Android, using SDK 2.6.2.
Each test scans for the glasses, authenticates and disconnects on exit.

| Test | What to check |
| --- | --- |
| `HandshakeTest` | Reaches authenticated SDK `READY` within 60 seconds. |
| `ImuTest` | Streams accelerometer, gyroscope and magnetometer values for 30 seconds. At `STREAM_START`, hold still for 5 seconds, gently tilt/rotate, then hold still again. Check the values follow your movement. |
| `HudTest` | Shows green **MAVERICK OK**, one second on / one second off for 16 seconds. Compare the real glasses with the live preview on the Pi screen. Both displays clear afterward. |

IMU logs show axes, units and timestamps at about two readings/second per sensor.
Every callback is checked; repeated/backwards SDK timestamps are reported separately.
The Pi preview renders SDK drawing commands; it is not an optical camera feed.

## Prepare

Use the same network for Mac and Pi. Enable Pi Bluetooth and Wireless debugging;
check its date/time and internet access. Power on and wear the glasses. Close
other apps connected to them and Bluetooth's **Pair new device** screen.

Local files required: root `glasses_sdk.key` and this folder's
`SECRETS.local.properties` with `github.user` and `github.token` (`read:packages`).

From the repository root on your Mac, replace `PI_IP:PORT` with the current
**IP address & port** on the Pi's main Wireless debugging page:

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$PWD/local_data/android-sdk"
export GRADLE_USER_HOME="$PWD/local_data/android-gradle"
export ANDROID_SERIAL="PI_IP:PORT"
~/Library/Android/sdk/platform-tools/adb connect "$ANDROID_SERIAL"
```

## Logs — separate Mac terminal

Replace `PI_IP:PORT` with the same address. Start this before running tests:

```sh
~/Library/Android/sdk/platform-tools/adb -s PI_IP:PORT logcat -T 1 -v brief 'MaverickTest:I' '*:S'
```

## Run all three

In the terminal where you ran the preparation commands:

```sh
for maverick_test in HandshakeTest ImuTest HudTest; do
  "Unit Tests/maverick/gradlew" -p "Unit Tests/maverick" \
    --no-daemon "-Dorg.gradle.jvmargs=-Xmx2g" --quiet \
    connectedDebugAndroidTest \
    "-Pandroid.testInstrumentationRunnerArguments.class=org.aerovision.maverick.$maverick_test" || break
done
```

## Run one test

Replace `HudTest` below with any test name from the table:

```sh
"Unit Tests/maverick/gradlew" -p "Unit Tests/maverick" \
  --no-daemon "-Dorg.gradle.jvmargs=-Xmx2g" --quiet \
  connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=org.aerovision.maverick.HudTest
```
