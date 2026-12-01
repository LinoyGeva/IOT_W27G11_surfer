# Garmin HRM tests

Two parts: unit tests that use synthetic data and need no hardware, and a
hardware check on a Raspberry Pi 4 running Android that streams live heart-rate
data from the Garmin HRM band over Bluetooth LE.

| Test | What to check |
| --- | --- |
| `heart_rate_test.dart` | Decodes synthetic Heart Rate Measurement (`0x2A37`) packets: 8/16-bit BPM, skin contact, energy, RR intervals, and rejects malformed packets. |
| `ble_connection_test.dart` | Reports one disconnect per connected → disconnected change, using synthetic connection states. |
| `widget_test.dart` | The app shows the latest status line and shows failures. |
| Live app (`lib/main.dart`) | Within 15 seconds it finds the band, connects and shows readings such as `72 BPM \| contact: yes \| RR: 833 ms`. BPM follows your pulse; taking the band off shows `Disconnected from ...`. |

## Prepare

Install Flutter (Dart SDK 3.14 or newer) and `adb`. From this folder:

```sh
flutter pub get
```

For the hardware check only: use the same network for your computer and the Pi.
Enable Pi Bluetooth and Wireless debugging. Wear the band (it only transmits
with skin contact) and close other apps connected to it.

Replace `PI_IP:PORT` with the current **IP address & port** on the Pi's main
Wireless debugging page:

```sh
export ANDROID_SERIAL="PI_IP:PORT"
adb connect "$ANDROID_SERIAL"
```

## Run the unit tests

No Pi or band needed. From this folder:

```sh
flutter test
```

Run one file by naming it, for example `flutter test test/heart_rate_test.dart`.

## Logs — separate terminal

`flutter run` already prints the `[HRM]` lines. To watch only them on the Pi,
start this before running the app:

```sh
adb -s PI_IP:PORT logcat -T 1 -v brief 'flutter:I' '*:S'
```

## Run the hardware check

In the terminal where you ran the preparation commands, from this folder:

```sh
flutter run -d "$ANDROID_SERIAL"
```

Allow the **Nearby devices** permission on the Pi if asked. Press `q` in the
terminal to stop the app.
