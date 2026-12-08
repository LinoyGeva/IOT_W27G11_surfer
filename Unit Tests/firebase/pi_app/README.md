# Firebase Pi app

A Flutter app for the Raspberry Pi 4 running emteria (Android 14). It creates a
Firestore document `test_entries/<uuid>` with `uuid`, `timestamp` and
`source: "synthetic"`, reads it back and compares the values. It keeps the
entry so you can see it in the Firebase console.

Verified on 2026-12-08: the live check passed on the Pi (emteria, Android 14 /
API 34) against the team's Firebase project on the free Spark plan.

It calls the Firebase REST APIs through `http` instead of the FlutterFire
plugins, because emteria has no Google Play services. It signs in anonymously,
so the admin service-account key never goes on the Pi.

| Test | What to check |
| --- | --- |
| `firestore_writer_test.dart` | Synthetic HTTP responses: anonymous sign-in request, document path and fields, read-back check, Firebase error messages. No network. |
| `widget_test.dart` | The app shows each status line and shows failures. |
| Live app (`lib/main.dart`) | On start it shows `PASSED: <uuid> at <time>`, and the document appears in **Firestore → Data → test_entries**. **Run again** adds another entry. |

## One-time Firebase setup

1. **Enable anonymous sign-in.** In the Firebase console, go to
   **Authentication → Get started → Sign-in method → Anonymous → Enable**.
2. **Allow the app to write test entries.** In **Firestore Database → Rules**,
   add this inside `match /databases/{database}/documents { ... }` and publish:

   ```
   match /test_entries/{id} {
     allow read: if request.auth != null;
     allow create: if request.auth != null
       && request.resource.data.keys().hasOnly(['uuid', 'timestamp', 'source'])
       && request.resource.data.uuid == id
       && request.resource.data.timestamp is timestamp
       && request.resource.data.source == 'synthetic';
   }
   ```

   Keep the existing `match /{document=**} { allow read, write: if false; }`
   block: a request is allowed if any matching rule allows it, so it only keeps
   every other collection locked.
3. **Create the local config.** Copy `cloud/SECRETS.example.firebase-app.json`
   to `cloud/SECRETS.firebase-app.json` (Git ignores it) and fill in:
   - `FIREBASE_PROJECT_ID`: **Project settings → General → Project ID**
   - `FIREBASE_API_KEY`: **Project settings → General → Web API Key**. If
     that row is missing, finish step 1 and reload, or register a web app
     under **Your apps → Add app → Web** and copy its `apiKey`.

   The values are compiled into the APK. A Firebase Web API key only
   identifies the project; the Firestore rules above control access.

## Prepare

Install Flutter (Dart SDK 3.14 or newer) and `adb`. From this folder:

```sh
flutter pub get
```

For the live check: connect the Pi to a network with internet access (Wi-Fi or
Ethernet, set up in emteria **Settings → Network & internet**; the app does not
connect by itself) and put your computer on the same network. Check that the
Pi's date and time are correct, then enable Wireless debugging. Replace
`PI_IP:PORT` with the **IP address & port** on the Pi's Wireless debugging page:

```sh
export ANDROID_SERIAL="PI_IP:PORT"
adb connect "$ANDROID_SERIAL"
adb devices
```

In PowerShell use `$env:ANDROID_SERIAL = "PI_IP:PORT"` instead of `export`.
`adb devices` must list the Pi as `device`. Only the first connection needs
`adb pair`, using the separate port under **Pair device with pairing code**.

## Run the unit tests

No Pi, network or Firebase project needed. From this folder:

```sh
flutter test
```

## Run the live check

From this folder:

```sh
flutter run -d "$ANDROID_SERIAL" --dart-define-from-file=../../../cloud/SECRETS.firebase-app.json
```

`flutter run` prints the `[FIREBASE]` lines. To watch only them in a separate
terminal:

```sh
adb -s PI_IP:PORT logcat -T 1 -v brief 'flutter:I' '*:S'
```

Press `q` in the terminal to stop the app. Then open **Firestore → Data →
test_entries** in the Firebase console and check that the document with the
printed UUID is there.

## Troubleshooting

| Message | Cause |
| --- | --- |
| `No supported devices found with name or id matching '--dart-define-from-file=...'` | `ANDROID_SERIAL` is empty in this terminal. Set it again, or write the address after `-d`. |
| `adb pair` fails with `protocol fault` | It used the connection port. Pairing uses the port under **Pair device with pairing code**; if `adb connect` already works, skip pairing. |
| `Missing FIREBASE_API_KEY or FIREBASE_PROJECT_ID` | The app was started without `--dart-define-from-file`, or the file has empty values. |
| `Anonymous sign-in failed: HTTP 400 ADMIN_ONLY_OPERATION` | Anonymous sign-in is not enabled (setup step 1). |
| `Create entry failed: HTTP 403 Missing or insufficient permissions.` | The Firestore rules were not published (setup step 2). |
| `Failed host lookup` / timeout | The Pi has no internet access, or its clock is wrong (check the date in Settings). |
