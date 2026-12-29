# Wi-Fi provisioning — Android/Chrome prototype

Status: **protocol engine, Android GATT service and Chrome browser page implemented;
Pi/Android Chrome discovery, protected scanning and reconnect verified on
2026-12-27**. Phone Wi-Fi configuration and saved personal-profile reuse are
implemented for a managed Pi. The user confirmed a successful personal-network
connection and radio-off/saved-network recovery from Android Chrome on 2026-12-27.
The test Pi has been provisioned as device owner with explicit user authorization.
Ordinary APKs still enforce the Android capability gate. Android pairing is approved only for this
debug test prototype. Production headless authorization remains deferred. Automatic surfer assignment follows the [account contract](controller-accounts.md). The
[phone setup proposal](../Documentation/PHONE_SETUP_PROPOSAL.md) owns the full
interface and deferred QR/custom naming decisions. The hub remains Android on Pi.

## Separation of connections

Phone → Pi management uses BLE and does not require Pi Wi-Fi. Wi-Fi operations
configure the Pi's optional internet connection for live upload or later sync.
Reading provisioning status works even with Wi-Fi off. This engine has no
recording or account mutation dependency and never starts, pauses or ends a session.

## Implemented boundary

- `main/WifiProvisioning.kt`: one owning-thread lease, command validation,
  asynchronous states, bounded request ledger, replay/conflict handling and
  credential-safe status. `ProvisioningWifi` is the platform boundary.
- `main/AndroidProvisioningWifi.kt`: main-thread Android scan/connect/cancel
  operations, capability checks, explicit managed-device restriction and cleanup.
- `main/ProvisioningGatt.kt`, `ProvisioningWire.kt`: Bluetooth GATT ownership,
  public device capabilities, protected framed commands and paged status.
- `main/PhoneSetupService.kt`, `PhoneSetupActivity.kt`, `PhoneSetupBoot.kt`:
  explicit opt-in foreground setup service, initial permission controls and
  restart after boot when previously enabled. No automatic recording start.
- `flutter_app/lib/device_setup_*.dart`: surfer-menu setup page, Web Bluetooth
  adapter, transport validation and connection-safe UI state.

The GATT service passes authorization to `submit` only in the enabled debug
prototype for a bonded peer. Protected Android GATT permissions additionally
require authenticated encryption (MITM protection), not a plain connection.
This is local testing authorization, not Firebase/device enrollment. The Boolean
argument remains an internal trust boundary, not a public browser assertion.
An unauthorized request receives `UNAUTHORIZED`, exposes no status/network list
and causes no radio operation. A discovered device or browser connection alone
must never set this argument to true. No real credentials may be exposed over
an unprotected, unauthenticated public GATT write.

## Commands

Complete UTF-8 JSON messages, at most 4,096 bytes, version integer `1`, canonical
lowercase UUID `request_id`. Unknown fields, invalid types, malformed UTF-8 and
unsupported operations are rejected. Transport fragmentation is not implemented
by the engine; the GATT framing below reconstructs one bounded message first.

```json
{"version":1,"request_id":"00000000-0000-4000-8000-000000000001","op":"scan_wifi"}
```

| Operation | Additional fields | Behavior |
| --- | --- | --- |
| `get_status` | None | Returns latest state without needing Wi-Fi or changing the radio. |
| `scan_wifi` | None | SCANNING → SCAN_COMPLETE or ERROR. |
| `connect_wifi` | `ssid`, `security`, `password` | CONNECTING → CONNECTED only for the requested SSID, or ERROR. |
| `connect_saved_wifi` | `ssid` | Reuses exactly one saved personal profile; no password field accepted. Same connection confirmation as new credentials. |
| `cancel` | None | Cancels current platform work; its last operation becomes ERROR/CANCELLED. |

SSID is 1–32 UTF-8 bytes without control characters; it is not trimmed. This
checkpoint accepts personal `wpa2`/`wpa3` with 8–63 printable ASCII password
characters, preserving spaces. Open/enterprise networks, raw 64-digit PSKs and
non-ASCII passwords are not supported by this checkpoint. Unsupported networks
can appear in scan results marked `unsupported`; do not present them as connectable.

Passwords are passed transiently to the OS adapter. They are not stored in
request/status objects, returned, logged or written into the recording database.
The request ledger retains only a private memory-only content digest and safe
result. Kotlin strings cannot promise immediate memory zeroization; do not add
logging of raw requests or platform configuration objects. Successful Android
profiles are retained by Android's Wi-Fi configuration storage.

## States, retries and cleanup

The transport now also supports the [equipment setup extension](phone-equipment.md).
Its shared request namespace permits 29 ordinary Wi-Fi/equipment/account operations and
reserves three cancel IDs. The standalone Wi-Fi engine behavior below remains
unchanged; the shared transport limit is applied first. Protected snapshots also
include current `capabilities` (`scan_available`, `configure_available`,
`wifi_reason`) so the browser refreshes controls after permission/radio changes.
Only these capability fields are merged; they never change the authorization mode.

Protected snapshots also carry `wifi_link`, rebuilt from Android on every read:
`state` (`UNKNOWN`, `OFF`, `DISCONNECTED`, `CONNECTED`), nullable `ssid`, and
`internet_available`. This is current connection state, independent of historical
setup operations and BLE lease replacement. Connected status requires a non-VPN
Wi-Fi network with an assigned IPv4 address. Internet confirmation requires that
network to be the validated default route. Android can hide the SSID/network ID;
an unavailable name is shown without falsely marking the Pi disconnected. See
[Android WifiInfo permissions](https://developer.android.com/reference/android/net/wifi/WifiInfo).

The phone presents Wi-Fi as a status card beside the sensor cards. Connected
networks stay collapsed behind **Change network**. Scanning opens selectable
rows; password entry and Connect sit directly below the selected row. Saved
personal profiles need no password, and manual SSID/security entry is an explicit
**Add network manually** action. Password validation happens before BLE submission;
the field clears on submission, closing selection or phone disconnection. The
final equipment review follows this card rather than appearing above Wi-Fi.

States: UNCONFIGURED, SCANNING, SCAN_COMPLETE, CONNECTING, CONNECTED, ERROR, CLOSED.
State JSON includes version, monotonic sequence, operation request ID, networks,
connection, safe error code and `backend_status: NOT_CHECKED`. Wi-Fi association
must not be interpreted as Firebase authorization or successful upload.

Identical mutating requests under one ID return that request's cached state
without repeating the operation. Changed content under a cached ID returns
ID_CONFLICT. Read latest status to obtain newer state rather than replaying an
old completed request. Only one mutating operation runs; a different request
gets BUSY. The lease caches at most 31 ordinary operations and reserves one
additional slot for cancellation, then returns REQUEST_LIMIT until a fresh
authorized lease is established. Old IDs are not silently evicted/reused.

Scan results are deduplicated by SSID/security, sorted by signal and limited to
32. Each result includes `saved: boolean`, true when a matching personal profile
is available on the managed Pi. Public info advertises `saved_wifi_supported`;
the phone sends the saved-profile operation only with that support flag.
The Android adapter waits for a successful scan-results broadcast instead
of immediately labeling cached results as a new scan. Errors/exception strings
are mapped to fixed codes; arbitrary exception messages cannot leak passwords.

Cancel/close invalidate late callbacks. Cancel's result refers to the operation
that was cancelled; its own ID caches that same result. Close cancels platform
work, clears the lease ledger and replaces status with CLOSED, removing network
details. This does not stop recording or erase any saved telemetry.
Cancel when no operation is pending preserves the successful/idle state and
does not disconnect the saved network.

## Android capability limits

The adapter requires required Wi-Fi/location permissions and
system location services for scans/SSID visibility. Android 13+ also checks
Nearby Wi-Fi permission. These are operation prerequisites, not prerequisites
for the BLE connection. The initial Pi **Phone setup** screen requests these
permissions; denial of optional Wi-Fi permissions does not prevent discovery.
On a managed Pi only, an explicit Scan/Connect request can enable a disabled
Wi-Fi radio and wait up to ten seconds. Discovery, authorization and status reads
never enable it. Cancel stops waiting but does not switch Wi-Fi back off.

Headless configuration requires device/profile owner or system-app eligibility;
actual APIs can still deny access. Ordinary apps return MANAGED_DEVICE_REQUIRED;
there is no fallback that opens a confirmation on an unattended Pi. An optional
debug management build is prepared below; it never assigns itself a role.

The adapter deliberately refuses to overwrite a matching saved SSID
(SAVED_NETWORK_EXISTS). Select a saved scan entry to reuse its personal profile.
Missing saved profiles return SAVED_NETWORK_NOT_FOUND; multiple matching personal
profiles return AMBIGUOUS_NETWORK. Password replacement remains manual on the Pi.
Failed/cancelled new attempts try to remove only the profile added
by this operation and restore the previous network. This is best-effort OS
cleanup, not a guarantee of atomic rollback across network changes.

Scan deadline is 15 seconds; connect is 30 seconds with 500 ms polling. Current
connection confirmation requires the selected network ID, requested SSID, completed
supplicant state and IPv4 assignment. IPv6-only validation remains future work.
Internet availability is conservative: only a matching default-route Wi-Fi
network identity with Android validation can set it true; redacted/unknown
identity is not treated as internet proof. Backend readiness is never inferred.

## Debug Android management provisioning

`-PmanagedWifiSetup=true` requires `-PpairedWifiSetup=true`. It enables only the
debug `HubDeviceAdmin` receiver and marks that APK `android:testOnly=true`, so
installation needs `adb install -r -t`. Default/debug-off and every release
build keep the receiver disabled and the test-only flag false. The receiver is
protected by `android.permission.BIND_DEVICE_ADMIN`, declares no password/wipe
policies and contains no enrollment, account, network or recording actions.

Building/installing the APK does not grant ownership. After a consistent backup,
no open session and explicit deployment authorization, Android's own command is:

```sh
adb -s DEVICE shell dpm set-device-owner --user 0 org.aerovision.hub/.HubDeviceAdmin
adb -s DEVICE shell dpm list-owners
```

This test-only registration can be removed with
`dpm remove-active-admin --user 0 org.aerovision.hub/.HubDeviceAdmin`. Never remove
unrelated admins/accounts or reset/reflash as an automatic fallback. Normal Wi-Fi
API capability checks still apply after a successful role assignment. This is
development provisioning, not a finished production enrollment process.

On 2026-12-27 the user requested phone Wi-Fi setup even with the Pi offline.
The prepared management APK passed debug/release/native-test builds, 112 JVM
tests (one integration test skipped), release/debug manifest inspection and a
native installed-package opt-in/test-only/binding-permission check. A separate
read-only account-feature probe saw zero app-visible accounts while the shell
reported one, so its compatibility result was explicitly inconclusive.

The initial real provisioning command was refused because accounts already exist.
The sole system account provider was `emteria.license`. Android automatically
rolled back the attempted admin registration: no owner and no active AeroVision
admin remained. The licensing account was preserved at that checkpoint. SQLite integrity
passed with zero open sessions/pending uploads; all five pre-attempt surfer
account/sensor preference files matched exactly. The normal hub was reopened.
After the user separately approved a temporary licensing-account logout and
confirmed reactivation access, Android account settings removed only that account.
The supported device-owner command then succeeded for AeroVision on user 0.
The user reactivated Emteria using their own code; a later reconnect confirmed
one system account with the licensing provider restored and AeroVision still
device owner. No reset, root/reflash or license credential collection occurred.

The Wi-Fi controls update passed 114 JVM tests (one opt-in integration test
skipped), 139 Flutter tests, clean analysis and debug/release/native-test/web
builds. The pre-update private backup passed SQLite integrity with zero open
recordings and zero pending rows. These local tests do not establish physical
network recovery.
The update is installed on the Pi and published to Firebase Hosting. Two
read-only native checks passed: installed debug management receiver/test-only
metadata, and current owner eligibility/available scan and configuration controls.
The hosted JavaScript SHA-256 matches the tested web build. Backend functions
and database rules were not deployed by this checkpoint.
The post-install private backup again passed SQLite integrity with zero open
sessions/pending rows. All account/sensor preferences were preserved; only the
normal UTC calibration cache changed among nine preference files.

For the actual phone procedure the user reloaded the published dashboard,
connected/authorized over BLE, scanned and selected a personal network/hotspot,
and reported “Joined the selected network.” Wireless ADB on the old address
subsequently reported offline, consistent with a network change; that is not
independent association or internet validation. In a separate check the user kept
phone BLE connected, turned Pi Wi-Fi off in Android settings, pressed Scan on the
phone, selected the saved network and confirmed that Wi-Fi turned on and the
saved network reconnected without re-entering its password or returning to Pi
settings. These are user-observed results, without a synchronized ADB capture.
Failed-password rollback, IPv6-only operation and sustained concurrent recording
remain unverified. No real recording was started for this Wi-Fi test.

### Status-card follow-up — 2026-12-27

The Wi-Fi card and inline credentials passed clean Flutter analysis, 142 full
client tests and the final 19 focused setup tests after adding inline error
feedback. Synthetic 390px previews were rendered and visually inspected. The
current-link/readiness extension passed 115 JVM tests (one integration test
skipped), debug/release/native-test builds, and two native Pi checks.

The first native check reported DISCONNECTED while Android's system status
reported enabled Wi-Fi, completed supplicant negotiation and active Wi-Fi
network agents. Replacing the legacy identifier-based status check with current
network/link properties corrected this; the repeated native check passed.
The corrected management APK is installed and the Hosting-only release is live;
served JavaScript matches the built artifact. No backend/rule deployment occurred.
The post-update private backup passed integrity, with zero open sessions/pending
rows and unchanged preference files including surfer credentials and selections.
The user confirmed a red dot on recording start and normal session end after
signing in. They initially still saw the old phone layout; HTTP checks found
one-hour caching of startup scripts. The Firebase release now uses the
[client startup/cache policy](../flutter_app/README.md), with content-hashed
bundles, inline bootstrap and entry-page revalidation. Using the fresh release
URL, the user then confirmed that the new connected Wi-Fi card and inline
password editor were visible. The layout and recording checks are accepted for
this bounded review; sustained operation and failure rollback retain the limits
above.
Evidence: `local_data/phone-setup/wifi-ui-20261227/`.
Private evidence is under `local_data/phone-setup/wifi-managed-20261227/`.

Android's [testing setup guidance](https://source.android.com/docs/devices/admin/testing-setup)
describes account-free device-owner provisioning. Emteria's
[first-start provisioning](https://emteria.com/kb/introduction-to-device-provisioning)
can preinstall an app as device owner, but is not reapplied to an already-set-up
device. Any license-account logout may require reactivation; user access to a
valid activation method and separate approval are necessary before considering it.

## BLE framing and ownership

One custom service with the following UUIDs (also defined in the browser adapter):

| Attribute | UUID suffix within `47b1xxxx-76c1-4d45-a4e4-66a8ea62d185` | Access |
| --- | --- | --- |
| Service | `0001` | Advertised, connectable, independent of Wi-Fi. |
| Device info | `0002` | Public read; version, controls mode and capability reasons only. |
| State | `0003` | Authenticated encrypted read/notifications. |
| Command | `0004` | Authenticated encrypted write with response. |

UUIDs are not a claim of identity. Public info has no surfer/account identity,
SSID, password or recording data. The browser's Firebase login is not forwarded
to the Pi. A separate signed, device-scoped grant assigns the surfer through the [account contract](controller-accounts.md).

Command characteristic writes carry application frames:

- `01 <payload length: uint16 little-endian> <UTF-8 JSON>`: submit one command.
  A partial command can span multiple ATT writes; max 4,096 JSON bytes and a
  30-second assembly deadline. Prepared writes and nonzero ATT write offsets
  are rejected. Invalid frames clear partial state; they are never logged.
- `02`: freeze the latest reply for a coherent paged read, cursor zero.
- `03 <cursor: uint16 little-endian>`: select a page in that frozen reply.
- `04 <after: uint32 little-endian>`: freeze a diagnostic page after this event
  sequence (0–1,000,000,000); zero requests the available history. It uses the
  same authenticated/owning-lease checks as every protected read/write. See
  [local diagnostics](#local-user-visible-diagnostics).

Each read of State returns a page encoded as
`01 <total bytes: uint16 LE> <cursor: uint16 LE> <up to 384 payload bytes>`.
The complete frozen reply is capped at 8,192 bytes and wraps the command result:
`{"version":1,"error":null,"status":{...engine state...}}`.
Android handles ATT read offsets using the negotiated MTU; pages stay below the
512-byte attribute limit. Device info is also frozen for each long read.
Browser commands use conservative 20-byte writes because Web Bluetooth does
not expose the negotiated MTU. UTF-8 is decoded after full reassembly, not per
fragment. Notifications are coalesced one-byte change hints; this browser
prototype refreshes status every two seconds while the setup page is active.

One phone owns access to the setup service. Android can report the hub's existing
glasses/sensor links to its GATT server too; those transport notifications never
claim the phone slot or cancel another device's connection. The first access to
a setup attribute claims that slot. Negotiated MTUs are tracked per link, and
repeated callbacks cannot start another advertiser while one is pending/active.
An authorized lease survives a transient
disconnect for 120 seconds, so accepted Wi-Fi work can finish and the same phone
can read its result after reconnecting. Other phones cannot take over that lease.
Expiry cancels unfinished work and clears private status. Explicitly stopping
phone setup, or turning Bluetooth off, closes its GATT state; neither action
starts/stops recording. Bluetooth re-enabling resumes an opted-in service.
Service/OS restart and boot re-advertising still require actual-image testing.
UNCONFIGURED means no setup operation in this lease, not proof that Android has
no existing saved/connected network.

## Prototype build and Pi checks

The user approved one-time Pi-screen pairing confirmation **for testing only**.
The final setup must not depend on that screen. Default debug and all release
builds have protected Wi-Fi controls disabled; release cannot opt into this
prototype through the build flag. The approved test APK is built with:

```sh
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
ANDROID_HOME="$PWD/local_data/android-sdk" \
GRADLE_USER_HOME="$PWD/local_data/android-gradle" \
raspberry_pi_hub/gradlew -p raspberry_pi_hub --no-daemon \
  -PfirebaseConfig=../local_data/firebase/aerovision.web.json \
  -PpairedWifiSetup=true assembleDebug
```

1. Check that recording is OFF and resolve any open session explicitly before
   updating; retain a consistent backup. Install the debug APK in place, keeping
   existing app data and the signed-in recording account.
2. In the Pi hub, open **Phone setup → Enable phone setup**. Grant initial Android
   permissions. Bluetooth must be on. Pi Wi-Fi need not be connected and may be
   off for the discovery check. Return to the normal hub screen; the separate
   setup service keeps running. Its notification can stop setup without touching
   the recording worker. Once enabled, boot tries to resume setup if permissions
   remain granted; unsupported/denied OS starts need reporting, not a success claim.
3. Open the new dashboard bundle over HTTPS in Android Chrome, signed in as a
   verified surfer. **Menu → Connect a device → Find Pi** opens Chrome's chooser.
   Select the advertised service and confirm public device info loads with Pi
   Wi-Fi off. Unsupported browser/HTTP and an unverified account cannot proceed.
4. **Authorize Wi-Fi controls** accesses protected attributes. Confirm Android's
   matching pairing request on phone/Pi for this test. If the image/client cannot
   establish authenticated pairing, keep controls unavailable; do not lower
   encryption requirements to make the test pass.
5. Inspect capability status. The normal debug APK may lack Android permission
   to save Wi-Fi networks. The user need not know whether it is a system/device-
   owner app: runtime metadata reports the restriction. No factory reset, root
   change or device-owner provisioning is performed automatically. A source build
   alone cannot establish headless Wi-Fi permission on this image.
6. With scan permission and Wi-Fi radio enabled (no network connection needed),
   scan the Pi-visible networks. Credential inputs stay disabled if direct
   network changes are unavailable. On an eligible image, try a new personal
   network and confirm actual requested SSID/IP. Existing saved SSID replacement
   is deliberately refused. An operation failure retains recordings.
7. Check disconnect/reconnect during scan/connect, failed credentials/timeouts,
   app refresh, stop/re-enable, Bluetooth off/on and boot restart. Verify the
   original recording account/queue remain intact and sensor/glasses connections
   can coexist. Keep injected tests separate from real sensor evidence.

The browser prototype was published to
[aerovision-iot Firebase Hosting](https://aerovision-iot.web.app) on 2026-12-26
using a Hosting-only deployment. Backend functions and database rules were not
deployed in this checkpoint. Future local builds still require an explicit
Hosting deployment before their changes appear online.

## Verification and next review

JVM tests use synthetic credentials and a fake Wi-Fi port; they exercise request
validation, offline status access, authorization rejection, retries/conflicts,
bounded results/ledger, cancellation, stale callbacks, wrong-network rejection
and secret-safe failures. Android adapter compilation does not establish its
actual scan, permission, profile cleanup or connection behavior on the Pi image.

Debug/release and native test APK builds pass. The local suite passes 104 JVM
tests, with one opt-in emulator integration test skipped. Flutter analysis is
clean and 133 Flutter tests pass, including framing, stale replies, read-only
mode, unverified accounts, 390-pixel layout and clearing password text on
disconnect. The real-project web release build also passes.

On 2026-12-27 the test APK was installed in place on the Raspberry Pi 4,
Android 14/API 34. The user verified Android Chrome discovery/connection,
Bluetooth pairing, a protected scan returning Pi-visible Wi-Fi networks, and
disconnect/reconnect followed by another scan without a second Pi-screen
confirmation. These scans used the real Android Wi-Fi adapter, not fixtures.

The first device test exposed duplicate app advertisements and outgoing
glasses/Atlas links being mistaken for phone connections. The ownership and
advertising guards above were corrected. A post-fix native dump showed exactly
one setup advertisement while the normal hub reported connected glasses;
phone scanning/reconnection then succeeded. The current app has no device/profile
owner and no system-app flag, so `MANAGED_DEVICE_REQUIRED` prevents credential
submission. No saved network was changed and actual connect/rollback remains
untested. Wi-Fi-off discovery, boot/power recovery, sustained concurrent sensor
data and other phone/browser versions remain unverified. The phone's exact
model/Chrome version was not collected. Private bench records and APK hashes are
under `local_data/phone-setup/pi-20261227/`.

Broader Pi/browser compatibility, headless permission provisioning and sustained
equipment coexistence are pending. So are
automatic surfer enrollment, remote sensor selection/session controls, production
headless authorization and independent multi-owner backlog upload. QR/custom
names remain deferred; no extra Linux process is introduced.

## Local user-visible diagnostics

The [logging catalogue](logging.md#required-offline-bluetooth-diagnostics) owns
visibility, safe event selection and user wording policy. The implementation
advertises `diagnostics_supported: true` in public device info; that flag contains
no private data. Older controllers omit it, so the dashboard keeps latest-error
feedback and sends no diagnostic request. No GATT attribute was added.

Frame `04` captures a **separate** diagnostic reply into the existing frozen
State pages. It does not submit a mutation, consume request IDs, cancel an
operation, or change the ordinary status. The browser reads its first page and
uses `03` to read the remaining bytes; a later `02` restores the ordinary State
snapshot. The transport serializes these exchanges with setup commands.

The maximum diagnostic reply is 4,096 UTF-8 bytes (within the existing 8,192-byte
reply ceiling):

```json
{
  "version": 1,
  "diagnostics": {
    "scope_id": "opaque UUID for this diagnostic scope",
    "now_ms": 12345,
    "latest_sequence": 8,
    "first_sequence": 1,
    "truncated": false,
    "health": [{"code": "WIFI_OFF", "component": "HUB", "level": "WARN", "count": null}],
    "items": [{
      "event_id": "stable UUID within this scope",
      "sequence": 8,
      "at_ms": 12000,
      "occurred_at": null,
      "code": "SCAN_FAILED",
      "component": "HUB",
      "level": "WARN",
      "request_id": null
    }],
    "next_after": null
  }
}
```

The UUID descriptions above are placeholders; runtime values are canonical UUIDs.
`at_ms`/`now_ms` use Android elapsed realtime. `occurred_at` is calibrated UTC or
null, never an untrusted Android date presented as verified UTC. The phone displays
monotonic age. `request_id` is a validated setup-operation UUID or null. An
aggregate event/health `count` may describe pending uploads, capped at one billion.
There are no names, MAC addresses, SSIDs, owner/session IDs, packets, raw exception
messages or credentials. Phone text is selected by known codes; unfamiliar codes
receive a generic safe message. Allowed components are HUB, STORAGE, CLOUD_UPLOAD,
MAVERICK, VAKAROS_ATLAS and GARMIN_HRM; levels are INFO, WARN and ERROR.

History retains at most 50 entries or 16 KiB of serialized entries, whichever
comes first; each entry is at most 512 UTF-8 bytes. The current health summary is
separate and bounded to 12 allowlisted conditions. Repeated unchanged state reads
create no extra rows; changed aggregate counts do not create repeated warnings.
Health appearance and disappearance are observed when diagnostics are read.
A disappearance adds generic `CONDITION_CLEARED`; Current status identifies what
remains active. Setup operation transitions are captured as their engines report
them, including errors replaced by a later operation.

`next_after` is the last returned sequence when another page remains, otherwise
null. Read again using that cursor, merging by `event_id`. `truncated` says the
requested cursor predates retained history. `first_sequence` is the oldest
available sequence (latest + 1 if empty). A cursor beyond latest restarts at zero.
When `scope_id` changes, discard previous events and restart from zero. A surfer
target change clears the journal; a new phone/expired lease/app restart creates a
fresh journal. The existing same-phone reconnect lease lasts 120 seconds. No
cross-reboot history persistence is promised. The phone also clears cached private
diagnostics on new-Pi selection/surfer handover/sign-out.

The dashboard refreshes incrementally alongside its existing two-second setup
poll and after actions, with a manual Refresh diagnostics button. It never gates
reads on successful surfer assignment or Pi internet. A failed diagnostic refresh
marks previous data stale and does not fail the separate account/setup operation.
Unexpected Bluetooth loss retains the phone's safe error and last received
history; intentional disconnect is not a failure. History has its own fixed-height
scroll area inside a collapsible card and does not automatically scroll.

Verification: JVM synthetic tests exercise safe projection, retained failures,
bounds/pagination/deduplication, cursor framing, unchanged mutation budget and
surfer scope reset. Flutter synthetic tests cover rendering, safe unknown-code
fallback, old-controller compatibility, disconnected late replies and diagnostics
before account assignment. `SetupDiagnosticsAndroidTest` is an opt-in, read-only
actual-Android health projection check (`setupDiagnosticCheck=true`); Android
build/tests alone do not verify phone-to-Pi BLE delivery or physical Wi-Fi loss.

2026-12-28 bench evidence: 138 JVM tests discovered (one optional integration
test skipped, zero failures), 159 Flutter tests and clean analysis; debug/release,
Android test and Firebase web builds passed. The updated APK was installed after
a stopped-session guard and private backup; the existing managed Wi-Fi role was
retained. The actual Pi read-only health test passed. The user confirmed current
status/recent events on Android Chrome, Pi Wi-Fi-off warning delivery while BLE
stayed connected, warning clearance/recovery when Pi Wi-Fi returned, and retained
history after a same-phone reconnect within the lease window. Deliberately failed
setup operations and replacement-phone isolation have synthetic coverage; physical
checks remain pending. No telemetry timing or cross-reboot diagnostic persistence
result is claimed.
