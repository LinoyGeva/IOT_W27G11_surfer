# Wi-Fi provisioning — first implementation checkpoint

Status: **protocol engine and Android Wi-Fi adapter implemented; transport not
connected yet**. No GATT service, browser page, startup advertising, credential
handoff or production authorization flow is enabled by this checkpoint. The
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
- No runtime owner creates these classes yet. The next checkpoint must add the
  BLE owner/lifecycle, authorized access, MTU framing and Android Chrome client.

The future service must pass verified authorization to `submit`; the Boolean
argument is an internal trust boundary, not an implemented login/bonding scheme.
An unauthorized request receives `UNAUTHORIZED`, exposes no status/network list
and causes no radio operation. A discovered device or browser connection alone
must never set this argument to true. No real credentials may be exposed over
an unprotected, unauthenticated public GATT write.

## Commands

Complete UTF-8 JSON messages, at most 4,096 bytes, version integer `1`, canonical
lowercase UUID `request_id`. Unknown fields, invalid types, malformed UTF-8 and
unsupported operations are rejected. Transport fragmentation is not implemented
here; the future GATT owner must reconstruct one bounded message first.

```json
{"version":1,"request_id":"00000000-0000-4000-8000-000000000001","op":"scan_wifi"}
```

| Operation | Additional fields | Behavior |
| --- | --- | --- |
| `get_status` | None | Returns latest state without needing Wi-Fi or changing the radio. |
| `scan_wifi` | None | SCANNING → SCAN_COMPLETE or ERROR. |
| `connect_wifi` | `ssid`, `security`, `password` | CONNECTING → CONNECTED only for the requested SSID, or ERROR. |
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
32. The Android adapter waits for a successful scan-results broadcast instead
of immediately labeling cached results as a new scan. Errors/exception strings
are mapped to fixed codes; arbitrary exception messages cannot leak passwords.

Cancel/close invalidate late callbacks. Cancel's result refers to the operation
that was cancelled; its own ID caches that same result. Close cancels platform
work, clears the lease ledger and replaces status with CLOSED, removing network
details. This does not stop recording or erase any saved telemetry.
Cancel when no operation is pending preserves the successful/idle state and
does not disconnect the saved network.

## Android capability limits

The adapter requires enabled Pi Wi-Fi, required Wi-Fi/location permissions and
system location services for scans/SSID visibility. Android 13+ also checks
Nearby Wi-Fi permission. These are operation prerequisites, not prerequisites
for the future BLE connection. Runtime permission UI is not wired yet.

Headless configuration requires device/profile owner or system-app eligibility;
actual APIs can still deny access. Ordinary apps return MANAGED_DEVICE_REQUIRED;
there is no fallback that opens a confirmation on an unattended Pi. This phase
does not provision a device owner, reflash the Pi or bypass OS permissions.

Current adapter deliberately refuses to overwrite a matching saved SSID
(SAVED_NETWORK_EXISTS). Reusing/replacing saved profiles is a later explicit
operation. Failed/cancelled new attempts try to remove only the profile added
by this operation and restore the previous network. This is best-effort OS
cleanup, not a guarantee of atomic rollback across network changes.

Scan deadline is 15 seconds; connect is 30 seconds with 500 ms polling. Current
connection confirmation requires the added network ID, requested SSID, completed
supplicant state and IPv4 assignment. IPv6-only validation remains future work.
Internet availability is conservative: only a matching default-route Wi-Fi
network identity with Android validation can set it true; redacted/unknown
identity is not treated as internet proof. Backend readiness is never inferred.

## Verification and next review

JVM tests use synthetic credentials and a fake Wi-Fi port; they exercise request
validation, offline status access, authorization rejection, retries/conflicts,
bounded results/ledger, cancellation, stale callbacks, wrong-network rejection
and secret-safe failures. Android adapter compilation does not establish its
actual scan, permission, profile cleanup or connection behavior on the Pi image.

Debug/release and native test APK builds pass. The local suite passes 100 JVM
tests, with one opt-in emulator integration test skipped. This checkpoint was
not installed on the unavailable Pi and has no new physical-device evidence.

Pi runtime checks, BLE advertising/MTU/authentication, browser integration,
headless permission provisioning and equipment coexistence are pending. QR and
custom names remain deferred; no extra Linux process is introduced.
