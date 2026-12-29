# Phone-managed Pi setup — interface proposal

**Status: planning reference; implementation has progressed beyond this draft.**
This file preserves the proposed setup experience, accepted planning decisions
and acceptance criteria. Current implemented behavior is documented in the
[Wi-Fi provisioning](../contracts/wifi-provisioning.md),
[equipment setup](../contracts/phone-equipment.md) and
[account handover](../contracts/controller-accounts.md) contracts. It does not
replace those contracts, the [controller contract](../contracts/controller-integration.md),
[database design](../contracts/firestore.md), or sensor packet specifications.

## 1. Agreed direction

- Add **Connect a device** to the signed-in surfer dashboard menu.
- First release: **Android phone, Chrome browser, existing HTTPS dashboard**.
  Do not require a separate installed phone app for this release.
- Start implementation with **BLE Wi-Fi provisioning**. QR labels and custom
  preassigned device names are deferred. This changes implementation order,
  not the final equipment-first setup sequence or the ability to skip Wi-Fi.
- Phone → Pi uses **BLE**. Pi → glasses, Atlas and HR band uses the existing
  Pi Bluetooth adapters. The phone does not become a sensor receiver or relay
  their telemetry during recording.
- Set up the devices in the supplied diagram's order: connect Pi → Pi scans →
  user selects devices → Pi connects → configure or skip Pi Wi-Fi → finish.
- Transfer the signed-in surfer's application UUID automatically, with verified
  authorization. Do not ask the surfer to enter a UUID or another password.
- Equipment setup has three independent stages: glasses, Atlas and HR. Users
  can enter/revisit any stage in any order and connect one device at a time.
  At least one of the three must be connected to continue; glasses are optional.
- Without glasses, collect connected sensor data on the Pi and upload it to the
  database/authorized coach when online. There is no surfer glasses display or
  glasses gesture control. Present the limitations explicitly on Finish.
- Allow Pi Wi-Fi to be skipped. Show offline/buffer limitations when the user
  presses **Finish configuration**. Wi-Fi can be added after the session to upload.
- The combined Finish warning and explicit acknowledgement are approved: the
  surfer reads the actual limitations and decides whether to proceed.
- Pending uploads do not block surfer handover. On the next Pi internet
  connection, upload each surfer's retained records under their original owner,
  independently of the currently selected surfer or whether anyone is signed in
  on the phone. This requires new device upload authorization, described below.
- Personal Wi-Fi and a phone hotspot are sufficient for the first release;
  campus/enterprise Wi-Fi is deferred.
- Normal setup must not depend on a Pi screen, mouse or ADB. Development and
  one-time Pi image provisioning are separate from the surfer's setup flow.

**Connectivity distinction:** phone internet is needed for first dashboard
sign-in and initial account authorization; mobile data is sufficient. The Pi
does not need Wi-Fi for the BLE setup link or local recording. Pi internet is
needed for live cloud delivery and later upload. The browser must already be
loaded and signed in; full cold-start use of the website without phone internet
would require a separate offline-web/PWA design and is outside this first release.

## 2. Browser boundary and feasibility checks

Chrome supports user-approved Web Bluetooth connections on Android. Chrome on
iPhone/iPad does not support website Bluetooth connections; iPhone is therefore
out of scope for this browser/BLE release. Future iPhone support needs a separate
transport/platform decision, such as a native companion. See
[Chrome's compatibility guidance](https://support.google.com/chrome/answer/6362090?hl=en).

Before committing to production implementation, prove these on the actual Pi image:

| Check | Required outcome |
| --- | --- |
| Browser access | HTTPS, feature detection, explicit user gesture and Android permission allow the Pi connection. Unsupported browsers get a clear supported-browser message. |
| Pi BLE peripheral | Android hub can advertise its setup service and run a GATT server. Its existing sensor connections use the central role; concurrent operation must work. |
| Radio coexistence | Phone setup, Maverick SDK, HR and Atlas do not create competing owners/listeners or prevent valid readings. |
| Headless Wi-Fi | The hub can save/connect a Pi Wi-Fi network without an approval dialog that must be accepted on the Pi. |
| First device connection | Glasses/sensor SDK or OS pairing requirements can be completed without a Pi-screen action. |
| Account handoff | A Pi without Wi-Fi can receive and verify backend-authorized surfer provisioning through the phone's online connection. |

Android provides a [GATT server API](https://developer.android.com/reference/android/bluetooth/BluetoothManager#openGattServer(android.content.Context,%20android.bluetooth.BluetoothGattServerCallback));
that API alone does not establish support on our Pi image. Advertising and
concurrent-role behavior remain hardware tests.

Headless Wi-Fi is a deployment prerequisite. Android restricts direct Wi-Fi
configuration for ordinary apps; relevant APIs exempt device/profile owners
and system apps. Proposed approach: provision the dedicated Pi hub with the
necessary managed-device capability once, then use supported Android APIs.
Confirm the exact image/API behavior before choosing this approach. Device-owner
status does not automatically remove every Bluetooth pairing dialog. Do not
promise headless operation through UI automation or undocumented permission
bypasses. See [Android Wi-Fi restrictions](https://developer.android.com/reference/android/net/wifi/WifiManager#addNetwork(android.net.wifi.WifiConfiguration)).

## 3. Navigation and screen structure

Use a full-width mobile setup page, with a short step indicator and one primary
action per step. Reuse the dashboard's typography, account session and error
styles. Keep technical IDs and raw diagnostics out of the ordinary flow.

```text
Surfer dashboard
  Menu → Connect a device
           1. Connect Pi
           2. Equipment: Glasses / Atlas / HR (any order; at least one connected)
           3. Pi Wi-Fi
           4. Review → Finish configuration
           Ready / Manage device
```

Show a compact persistent header after Pi connection:

```text
< Back                  Connect a device
AeroVision Pi · AV-042       Connected
Surfer: Shelly               Account confirmed
Step 2 of 4 · Equipment
```

Names and numbers in mock layouts are illustrative, not real hardware evidence.
Phone → Pi connection, sensor readiness, and live upload readiness are separate
statuses. A connected phone must never make the UI claim live upload is available.

### Step 1 — Connect Pi and confirm the surfer

1. Explain: “Turn on your Pi and keep your phone nearby.”
2. **Find Pi** opens Chrome's system Bluetooth chooser, filtered to our setup
   service. Browser security requires this user-initiated chooser; do not design
   an unrestricted automatic background scan or promise a custom Pi scan list.
3. Show connecting progress, then the Pi's stable product identity and friendly
   name. BLE address/name alone is not a trusted identity.
4. Apply the approved commissioning authorization before accepting sensitive
   commands. QR labels are a later enhancement, not a prerequisite for the first
   BLE discovery/status prototype. The authenticated channel for real Wi-Fi
   credentials must still pass the first milestone's security/OS feasibility check.
5. Automatically obtain the current verified surfer from backend `/me` and
   authorize its application UUID on this Pi. Display the surfer's name and a
   confirmed result, without displaying or editing UUIDs.
6. Enable **Continue** only after the Pi confirms the account binding.

**Later QR enhancement, deferred from the initial milestone:** imagine two nearby Pis called AV-042 and
AV-043. Each has its own setup label on the enclosure. Scan the label on the Pi
you are holding, or enter its private setup code on the phone. This identifies
and authorizes the correct physical Pi without clicking a confirmation on its
screen. It is not Wi-Fi setup, a surfer UUID, or an ADB pairing code. The user
approved the printed QR approach; its provisioning protocol remains to be specified.
Do not require a QR scanner, label printing or custom device pre-naming to begin
the BLE provisioning milestone. First discovery uses the setup service UUID and
the Pi's existing system Bluetooth name where available. A system name helps
selection but is not an authorization credential; a missing name must not break
service-based discovery.

The AeroVision QR is created by our provisioning process for each Pi; do not
assume the hardware already includes a usable AeroVision setup label. Assign a
stable hub ID and unique setup credential, securely provision the matching
device-side information, then print the label for that Pi's enclosure. An
existing manufacturer/serial label is not automatically a setup credential.
No QR-generation/provisioning tool is implemented by this proposal.

Scan the QR inside the dashboard, with a manual setup-code fallback. QR data
must not contain a surfer UUID, Firebase login tokens, administrator credentials
or Wi-Fi passwords, and its private setup material must not enter URLs/browser
history, logs or Git. Do not share one setup credential across multiple Pis.
Keep ordinary reconnection and surfer handover separate from label creation;
reset/replacement and credential rotation need an explicit recovery procedure.

Empty/error states have a local **Try again** action: Bluetooth off, browser
permission denied, no Pi found, connection timeout, incompatible hub version,
or account authorization failure. Canceling the chooser is not a fatal error.
Keep successful steps and form entries so the user does not start over.

**Existing session:** reconnecting the phone must not start, resume, end or
reassign a session. If the Pi is recording, show its status and keep account and
equipment changes locked. If paused, offer **Keep current session** or an
explicit **End session and configure** action. Confirm that final end before
changing the recording setup. Wi-Fi/upload maintenance remains separately available.

### Step 2 — Connect equipment through the Pi

Three independent pairing stages, shown as selectable tabs/cards. The initial
display order is glasses, Atlas, HR, but it does not enforce a sequence. Users
can open any stage, find/select/connect its device, then revisit another stage
without losing successful connections. Each stage has its own progress/error.

```text
Equipment
[ Glasses · Not connected ] [ Atlas · Connected ] [ HR · Not connected ]

Selected stage: Atlas
Find Atlas → choose device → connect → Pi confirms connection

1 of 3 connected                       [ Continue ]
```

| Card | Content and actions |
| --- | --- |
| Glasses | Selected name; connecting/ready/error; battery if the SDK reports it; **Find glasses**, **Connect**, **Change**, **Remove**. |
| Vakaros Atlas | Selected name; connected and fresh-data status; last-reading age; **Find Atlas**, **Connect**, **Change**, **Remove**. No inferred battery or GNSS-fix claim. |
| Heart-rate band | Selected name; connected and fresh nonzero/contact-qualified data status; **Find HR band**, **Connect**, **Change**, **Remove**. |

The phone asks the Pi to scan. The Pi returns candidates; the phone displays
them in a bottom sheet with name, type hint and a short identifier to distinguish
duplicates. The user selects explicitly. Do not choose an arbitrary strongest
signal or treat a device name as proof of its type.

Pi-local candidate IDs are opaque to the browser. The Pi resolves the actual
Bluetooth identity and validates the selected device's service/SDK capabilities.
It also rejects assigning the same source to incompatible roles. The phone
does not pair directly with HR, Atlas or glasses.

**Remove** clears that source from the Pi's chosen setup; it does not delete
recordings or silently erase unrelated OS Bluetooth bonds. An unselected source
is not recorded, shown or automatically assigned later. A selected source that
temporarily loses data retains the existing automatic reconnect/recovery policy.
The review must distinguish these cases: “not selected” means excluded;
“selected, unavailable” means it may recover and begin supplying data. Its Finish
warning must say that data is currently unavailable and will resume if the
selected source recovers, rather than promising it stays excluded all session.

Distinguish these outcomes: **Not selected**, **Searching**, **Connecting**,
**Connected — checking data**, **Ready**, **No fresh data**, **Disconnected**,
and an actionable connection error. A saved selection or successful GATT
connection is not proof that a source is ready to record/show data. Reuse the
existing [freshness policies](../Parameters/README.md); do not invent a second
set of thresholds in the browser. A connected HR band without usable readings
should suggest wearing/adjusting the band.

**Continue** is disabled until the Pi confirms at least one current device
connection among glasses, Atlas and HR. A checkbox, discovered candidate,
saved selection or old OS bond does not count. Once one is connected, Continue
may move to Wi-Fi while the other two stages remain incomplete. No limitation
acknowledgement is shown at this point; it belongs to Finish.

Completion policy:

- No device connected: cannot Continue or Finish; offer **Connect a device**.
- Any one, any two, or all three connected: may continue and finish, subject to
  identity/storage checks and acknowledgement of the actual limitations.
- No glasses: do not block sensor recording, database upload or coach viewing.
  Clearly separate “surfer display unavailable” from “coach live upload available.”
  Live coach viewing still requires Pi internet, backend authorization and
  session sharing; offline data is saved locally and uploaded later.
- Connection and usable measurements remain distinct. A connected band without
  a usable pulse can satisfy the connection minimum, but Finish must warn that
  usable heart-rate metrics are currently unavailable and suggest adjusting it.
- Glasses-only is allowed under the one-of-three rule. Warn that no HR or Atlas
  measurements will be recorded or shown until those sources are added. Do not
  invent readings or imply that pairing glasses creates HR/Atlas data. The current
  hub capture path does not implement a glasses motion stream; adding one would
  be a separate feature, not an implicit part of this setup proposal.

List exactly which data sources will supply recorded/displayed metrics. Do not
manufacture missing values, substitute zeros, or label fixtures as real devices.

### Step 3 — Pi Wi-Fi, with an explicit offline option

Heading: **Connect the Pi to Wi-Fi**. Explain: “Wi-Fi enables live upload and
sync. You can record offline and connect Wi-Fi after your session.”

- Ask the Pi to scan for networks; show the networks visible to the Pi, not a
  phone scan. Include **Refresh** and **Add hidden network**.
- Select SSID, enter password with a reveal toggle, then **Connect Pi**.
  The browser cannot retrieve a phone's saved Wi-Fi password automatically.
- Show association, internet check, and backend authorization as separate
  progress/results. An SSID connection alone does not mean live delivery works.
- First release: personal WPA2/WPA3 networks and a phone hotspot supported by
  the Pi. Enterprise/campus certificate networks and
  captive-portal login require a separate design; label them unsupported rather
  than looping on “wrong password.” A supported router or phone hotspot is an
  alternative. The browser cannot turn on the phone hotspot automatically.
- Preserve the currently working network when a new attempt fails where the
  platform permits; report the actual resulting state over BLE.
- Secondary action: **Continue without Wi-Fi**. Continue to review without an
  immediate warning modal. This does not silently acknowledge the final warning.

Online readiness requires Pi-reported internet reachability and a successful
authorized backend check. Failure to reach the backend can allow offline setup
if an existing valid local recording identity is available. A known invalid or
revoked identity is an account error, not an offline-mode override.

### Step 4 — Review and Finish configuration

```text
Review configuration

Pi            AeroVision Pi · AV-042
Surfer        Shelly · confirmed
Glasses       Not selected                        [Edit]
Atlas         Ready
Heart rate    Not selected                        [Edit]
Live upload   Unavailable                         [Edit Wi-Fi]
Surfer HUD    Unavailable · glasses not connected
Local buffer  Remaining capacity reported by Pi
Queued data   Pending records / sessions reported by Pi

[ Finish configuration ]
```

Show precise status text as well as icons; do not rely on color alone. The
review is a summary, not a series of forced acknowledgement dialogs.

On **Finish configuration**, fetch fresh Pi status, check account/configuration
revision, equipment readiness and storage, then compute the following result:

| Pi-confirmed state | Result on Finish |
| --- | --- |
| All three devices and live upload ready | Save the confirmed configuration, then show Ready. |
| Only HR ready | Show missing-Atlas warning; allow explicit continuation. |
| Only Atlas ready | Show missing-HR warning; allow explicit continuation. |
| Glasses absent; at least HR or Atlas connected | Warn that the surfer has no glasses display/gesture controls. Allow recording and coach/database upload; expose phone session controls. |
| Only glasses connected | Warn that HR/Atlas measurements are unavailable; allow explicit continuation without claiming an implemented motion stream. |
| Connected source has no usable fresh metrics | Warn about currently unavailable metrics and possible recovery; do not count connection as proof of usable telemetry. |
| Live upload unavailable; recording identity valid | Show offline/buffer warning; allow explicit continuation. |
| Several limitations, including missing glasses and/or no live upload | One combined warning sheet covering every applicable limitation. |
| Clock time unverified | Include an additional warning that timestamps use the Pi date and will be marked unverified, following the existing clock contract. |
| No connected device, invalid current recording identity, full/unhealthy storage, or lost phone–Pi link | Do not finish; identify the blocking item and give its repair action. |

Example final warning, for Atlas-only/offline setup:

> **Finish with limited recording?**
>
> - Only Atlas data will be recorded and shown. Heart rate will be unavailable.
> - Glasses are not connected. The surfer has no glasses display or gesture
>   controls. Use the phone to start, pause, resume and end recording. Sensor
>   data can still be saved and uploaded for the coach/database. If the phone
>   disconnects, recording continues; reconnect it to operate session controls.
> - Live upload is unavailable. Data will stay on the Pi within its remaining
>   local buffer. Recording stops if that buffer fills; saved data is not overwritten.
> - Connect the Pi to Wi-Fi after your session to upload saved data.
>
> **Remaining buffer:** current Pi-reported sample and byte capacity.
>
> ☐ I understand these limitations.
>
> **Go back** / **Finish anyway**

For HR-only, use: “Only heart-rate data will be recorded and shown. Atlas data
such as speed, course, heading, heel and trim will be unavailable.”
For a selected but unavailable HR band instead of an unselected one, use:
“Only Atlas data is currently available. Heart-rate data will be recorded and
shown if your selected band reconnects and provides usable readings.” Apply
the corresponding wording for a selected but unavailable Atlas.

The user approved this warning/acknowledgement approach. One acknowledgement
covers the actual combined limitations. Go back preserves
selections. Finish anyway stays disabled until acknowledged. If conditions
change while the warning is open, refresh the review and ask for acknowledgement
of the new limitations instead of accepting an obsolete warning.

Do not promise a fixed number of recording hours. Capacity depends on retained
samples, payload sizes, session count and free storage. Read usage and limits
from the Pi; [Parameters](../Parameters/README.md) owns current capacity and
stop-on-full policy. Leave room for final end/recovery; never offer to erase
pending uploads to make Finish succeed.

Finishing setup does **not** start a recording. After the Pi acknowledges the
saved configuration, show **Ready for recording**, the source/live-upload/buffer
summary and **Manage device**. Glasses taps and paused swipes retain the
implemented [session controls](../contracts/controller-integration.md).

### Session control without glasses

The phone must expose **Start**, **Pause**, **Resume**, and a confirmed **End
session** action after configuration. Keep these accessible with any equipment
set; make them prominent when glasses are absent. This is a proposed extension,
not a feature already implemented in the browser.

Commands go over the authorized phone–Pi BLE link to the same Pi session
controller/recording worker as the glasses gestures. Pi acknowledgement, not a
phone-side toggle, determines the displayed recording state. Pause/resume keeps
the same UUID; final end commits locally before the next Start gets a fresh UUID.
Duplicate commands and mixed phone/glasses input must not create duplicate
sessions or invert state: request explicit actions with a session ID/revision,
not a remotely replayable generic “toggle.” Keep setup and session controls
owned by the hub service, independent of whether the Pi Activity is visible.

With no glasses and no phone link, an active Pi recording continues, but the
surfer cannot operate these controls until the phone reconnects. Include that
consequence in the missing-glasses Finish warning. Do not silently stop the
recording on browser closure or treat a background mobile tab as continuously
connected. The phone is a controller, not a required telemetry relay.

## 4. Wi-Fi and upload after a session

From **Connect a device → Saved Pi → Wi-Fi & uploads**:

1. Reconnect over BLE with authorized management access. The previous surfer
   does not need to return or sign in for their authorized buffered data to upload.
2. Show pending uploads, remaining buffer and the current network. Show only
   aggregate previous-surfer queue status to a surfer without access to those
   sessions; do not expose another surfer's identity, readings or history.
3. Add or select Pi Wi-Fi; report backend connectivity and upload progress.
4. The Pi's existing retry/idempotency worker uploads retained records directly.
   The phone is not an upload proxy and may disconnect once the Pi is online.
5. Say **All data uploaded** only after server acknowledgements are consumed;
   Wi-Fi connected is not sufficient. Failures retain records and a retry action.

No sensor rescan, new session or active recording is required for this path.
Preserve original owners, session/sample IDs and timestamp provenance. Reconnecting
or changing Wi-Fi must not silently finalize a session, create a new one, or
rewrite buffered dates. Network changes during active recording must not stop
capture; any necessary OS transition is reported honestly.

Example: surfer A records without Wi-Fi, ends the session and hands the Pi to
surfer B. B configures their own recording identity without waiting for A's
upload. When the Pi later gets internet, it uploads A's data as A and B's data
as B. Neither person's records are reassigned, and neither phone must stay
connected. The Pi also retries on a saved network without a phone connected.

The backlog still consumes the same bounded local buffer. Switching surfer
does not clear it or reset its capacity. A full buffer can block new capture
until uploads free capacity; that is a storage limit, not an ownership-transfer
requirement. Server-rejected/revoked upload authority must be reported and data
retained; changing the current surfer must not bypass those checks.

## 5. Authorization and account transfer

The browser derives the surfer UUID from authenticated backend `/me`; the Pi
does not trust an arbitrary UUID sent by a nearby browser. Only verified surfer
accounts may configure their recording identity. Existing coach/group viewing
permissions do not grant device provisioning rights.

Proposed new backend capability: authenticated device enrollment and scoped
controller credentials. A phone online over mobile data can broker a
backend-authorized, Pi-specific handoff over BLE while the Pi has no Wi-Fi.
The Pi must verify this handoff offline using a provisioned public trust anchor,
a fresh Pi challenge and established secure provisioning/signature libraries.
Specify and review that protocol before implementation; it is not an existing API.
The UUID is an identity field, not the authorization proof.

- Bind provisioning to the selected Pi, current surfer, configuration transaction
  and one-time challenge; reject duplicate/stale/foreign authorization attempts.
- Handle the Pi's potentially unverified clock with an explicit freshness design;
  do not quietly disable authorization checks to permit offline setup.
- Bind recording authority to the current surfer and device. Separately retain
  narrowly scoped upload authority for each previous surfer's already-recorded
  sessions, with revocation and renewal independent of the current phone login.
  No administrator keys, user passwords, or the browser's
  long-lived Firebase refresh token are copied to the Pi.
- The browser keeps Firebase Authentication. The current Pi/backend Firebase
  sign-in flow needs an explicit extension; UUID transfer alone cannot replace it.
- If both devices are fully offline and this surfer has never been authorized
  on this Pi, initial account authorization cannot complete. Previously confirmed
  local ownership/configuration remains usable offline under the existing policy.
- Reconnecting the same authorized surfer refreshes management access; it must
  not invoke the current explicit-login “end paused session” behavior.
- Changing surfer requires a deliberate handover with no open session, but
  does not require an empty upload queue. Finalize the previous session first;
  retain its original owner and upload authorization, then bind future recording
  to the new surfer. The previous surfer's authority becomes backlog-upload-only,
  not permission to create fresh recordings for them after handover.
- The backend authorizes each request against the device's durable enrollment
  and its owner/session-scoped upload delegation. The selected surfer is not
  proof of ownership of all rows on that Pi. A new surfer must not receive the
  previous surfer's credentials, private history, or general account privileges.
- A normal surfer switch or phone sign-out does not revoke already-authorized
  backlog upload. Explicit security revocation still applies. Device credential
  renewal should not normally require a previous surfer to sign in again.

**Current implementation gap:** the implemented uploader uses the current
surfer's Firebase credentials and holds data for other owners. It does not yet
support this independent multi-surfer backlog upload. Implement and test a
device-scoped authorization path and persistent per-owner/session grants before
claiming this behavior. Legacy queued records without the required delegation
need an authorized migration; a stored owner UUID alone cannot authorize upload.

Protect management traffic and Wi-Fi credentials using authenticated provisioning
and an established protected channel. Do not rely on a friendly device name or
unauthenticated BLE “Just Works” as the only authorization. Store secrets in
platform-protected storage outside Git; do not return Wi-Fi passwords in status,
put them in URLs, include them in logs, or send them to Firestore. Advertising
contains the setup service/product identity, never surfer identity or credentials.

## 6. Pi/browser interface — proposed boundary

Keep the interface transport-independent in Dart, with an Android Chrome Web
Bluetooth adapter. The Pi adds its GATT server/provisioning coordinator under
`raspberry_pi_hub/main/`; it continues to reuse the existing device adapters and
recording worker. Do not introduce a Linux/Android bridge.

Proposed operations, with final UUIDs/wire encoding chosen in a later contract phase:

| Operation | Pi-owned result |
| --- | --- |
| Read capabilities/status | Stable hub ID, protocol version, management authorization, account binding, session state, config revision, source readiness, network/backend state, buffer/storage and queue status. |
| Authorize setup | Verify possession and backend-authorized surfer binding; acquire one configuration writer lease. |
| Scan equipment | Bounded scan; stream typed candidates and completion/error; permit cancellation. |
| Select/connect source | Validate candidate/capabilities, connect through its adapter, report actual readiness. |
| Scan/configure Wi-Fi | Pi-visible networks; apply requested network through supported OS APIs; report association/internet/backend outcomes. |
| Validate/finish | Recheck a fresh revision and acknowledged warning set; durably confirm configuration without starting a session. |
| Start/pause/resume/end session | Explicit, authorized, idempotent actions against the Pi's current session/revision; return durable state and reject stale actions. |
| Read upload status | Counts, acknowledgement progress, storage and actionable error; no raw sensor history over this setup channel. |
| Handover recording identity | Finalize any open session explicitly, retain all prior owners' buffers and upload grants, and assign only future sessions to the new surfer. |

Use request IDs, versioning, bounded payloads, cancellation and safe retries.
Handle BLE MTU fragmentation/reassembly, ordered status sequence numbers and
full-status resynchronization after reconnect. Do not assume a command fits in
one GATT write. Duplicate Finish requests return the original result rather
than starting another setup/session. Permit only one authorized configuration
writer; another phone gets a clear busy message, not a silent takeover.

Selecting equipment and testing Wi-Fi have real side effects before Finish.
Keep the last confirmed configuration separate from the working draft. During
configuration, Pi-side recording guards prevent a glasses tap from starting
against a partially applied new identity/device set. Browser closure or an
expired lease must not auto-finish. Restore the last confirmed equipment where
possible and report restoration failures. Do not promise atomic rollback of an
OS Wi-Fi change or delete useful saved networks on Cancel.

After Finish, loss of the phone/BLE link does not end recording, disconnect the
sensors or prevent later upload. The browser can close. On reconnect, load the
Pi's actual state; never recreate it from stale browser state. Refresh/page
backgrounding may lose Web Bluetooth access, so every step must recover safely
without requiring continuous phone background execution.

## 7. Reviewable implementation phases

Each phase gets a separate commit and user review before continuing.

### First milestone — BLE Wi-Fi provisioning

Use [Provision-BLE's architecture](https://forums.raspberrypi.com/viewtopic.php?t=396702)
and [repository](https://github.com/ragabone/provision-ble) as references. Its
target is Raspberry Pi OS with BlueZ/GLib and NetworkManager. Our Pi runs Android
directly, so the equivalent belongs in the hub's Android service/GATT and Wi-Fi
adapters. Do not introduce a Linux daemon, NetworkManager, a bridge, SSH or
screen sharing as runtime dependencies. This is an architecture reference,
not a claim that the upstream daemon is installed, security-reviewed or runnable
on our Android image. The repository README and release descriptions report
different milestone coverage; verify any reused component rather than assuming
the release's Wi-Fi functionality exists in every checkout.

The first observable flow is:

```text
Power Pi with no saved Wi-Fi
  → Pi advertises setup service independently of internet
  → Android Chrome: Connect a device → Find Pi
  → Connect over BLE and read capabilities/current state
  → Request Pi Wi-Fi scan → display Pi-visible networks
  → Select SSID and enter password → Connect Pi
  → Pi applies network configuration and reports the result over BLE
  → Show Wi-Fi association, internet and backend readiness separately
```

Scope the initial GATT boundary to three characteristics:

| Characteristic | Access | Purpose |
| --- | --- | --- |
| Device info | Read | Protocol/platform version, internal hub identity and supported Wi-Fi/authorization capabilities. No surfer or secret data. |
| State | Read + notify | Current request ID, sequence, scan/connect progress, results, safe error codes and actual network readiness. Read restores the latest state after missed notifications. |
| Command | Write | Versioned requests to read status, scan networks and connect a selected network; request IDs make retries identifiable. Sensitive commands require authorized protected access. |

Minimum states: **UNCONFIGURED**, **SCANNING**, **SCAN_COMPLETE**,
**CONNECTING**, **CONNECTED**, **ERROR**. Report unsupported operations and
permission restrictions explicitly. Do not describe every connection error as
“wrong password.” CONNECTED requires confirmation of the requested network,
not a successful API submission or an unrelated previously connected SSID.
An IP address/Wi-Fi association does not prove internet or backend access.

Implementation sequence inside this milestone:

1. Define the versioned protocol, bounded scan results, request/error handling
   and transport tests. Account for negotiated MTU, partial writes, status
   fragmentation and reconnect resynchronization.
2. Add an Android provisioning service that can advertise and expose the GATT
   boundary without waiting for network access. Reuse the existing hub lifecycle
   and keep sensor connections and recording independent.
3. Add the Android Chrome Web Bluetooth client and a minimal Wi-Fi setup page
   under the surfer dashboard. No QR scanner, custom-name screen or label
   generation is required. Use the existing system name where available.
4. Add Android Wi-Fi scan/connect adapters with explicit capability reporting.
   If this image lacks managed-device/system Wi-Fi permission, return a clear
   unsupported/permission-required result rather than claiming success or
   silently opening an approval dialog on an unattended Pi.
5. Verify protected credential transfer and headless permission/pairing on the
   actual image before using real passwords. Deferring QR does not approve
   sending passwords through an unauthenticated public BLE characteristic.
   Until these gates pass, use synthetic credentials/transport tests only.
6. When hardware is available, test first boot without Wi-Fi, successful and
   failed scan/connect, disconnect/retry, retained credentials after reboot,
   coexistence with equipment connections, and preservation of recording data.

Reference notes: the forum also raises negotiated MTU and credential-protection
questions. Handle those explicitly in our implementation; do not copy a fixed
packet size or command logging that can reveal credentials. Provisioning
completion must leave a way to reconnect later for equipment management and
post-session Wi-Fi; do not blindly copy a first-boot-only shutdown policy.

### Following milestones

1. **Complete feasibility and interface checks:** simultaneous equipment links,
   secure account handoff with Pi offline and the remaining full-setup behavior.
   Record explicit blockers; simulations are not hardware verification.
2. **UI prototype:** add surfer-only navigation and all screens using an explicit
   synthetic Pi adapter; review wording, layouts, warning timing and recovery.
   A developer fixture must never appear as a real configured Pi.
3. **Pi discovery and authorization:** implement management ownership, account
   handoff, device-scoped/per-session upload delegation across surfer changes,
   request/retry/status contract and reconnect tests in isolation. Cover grant
   renewal/revocation and authorized migration of existing queued data.
4. **Equipment and controls:** three freely accessible pairing stages with a
   one-of-three connection minimum, readiness and safe draft/confirmed setup;
   add phone session controls using the existing recording worker, including
   headless/background operation without glasses or the Pi Activity.
5. **Buffer and Finish integration:** reuse the first milestone's Wi-Fi control;
   add real capacity reporting, fresh warning evaluation, explicit acknowledgement
   and durable completion of the complete equipment/account setup.
6. **Upload later and end-to-end review:** offline recording for A, handover to B
   with A's data pending, later automatic Wi-Fi upload for both original owners,
   phone sign-out/disconnect, app refresh, concurrent phones, account mismatch, full buffer,
   no Pi-screen interaction and preservation of all original records.

Until the Pi returns, UI/contract/fake-transport work can be prepared locally.
Feasibility gates remain pending and must be resolved before promising delivery
of the complete headless flow.

## 8. Acceptance checklist

- Android Chrome opens setup from the surfer dashboard; no second surfer login
  or manual UUID entry is required after dashboard authorization.
- A phone with mobile data configures a Pi that has no Wi-Fi through BLE.
- Pi scans and owns equipment connections; phone radio proximity alone cannot
  make a Pi-inaccessible source appear ready.
- All three pairing stages can be revisited in any order. Continue is disabled
  with zero connections and enabled after any one confirmed device connection.
- Missing devices or usable metrics show precise limitations on Finish; no
  glasses does not block sensor recording/upload, and zero connections cannot
  be acknowledged away.
- Without glasses, HR/Atlas data still records locally and reaches the database/
  authorized coach when online; the surfer HUD is unavailable. Phone controls
  work over BLE without a Pi screen. Closing the phone does not stop capture.
- Glasses-only can finish with an explicit no-HR/Atlas warning; no unsupported
  motion recording or invented measurements are promised.
- Skipping Wi-Fi has no premature modal; Finish shows no-live and bounded-buffer
  consequences, combined with any missing-source/time warnings.
- Network connection without backend authorization never claims live upload ready.
- Finalized setup survives phone disconnection and Pi app restart, while recording
  itself remains OFF after restart under the existing recovery policy.
- Add Wi-Fi after a session without a sensor rescan; upload and acknowledge the
  original queued records without changing owner/IDs/time provenance.
- A records offline, ends, then B starts using the same Pi while A's data is
  still pending. On later internet access, both owners' data upload correctly
  without A signing in again or a phone remaining connected. B cannot view A's
  private data through device management. The same behavior survives a Pi restart.
- Radio/permission failure, stale review, wrong account and failed network setup
  preserve valid selections and existing data, and offer a relevant repair action.
- No credentials in logs/URLs/Firestore, no direct Firestore client access, no
  silent queue deletion, and no normal dependence on the Pi screen or ADB.

## 9. Review decisions and remaining items

Confirmed:

- Combined Finish warning plus explicit acknowledgement: approved. The surfer
  decides whether to proceed with the stated limitations.
- No upload-queue gate on surfer handover. Later connectivity uploads each
  original owner's authorized data independently of the current surfer.
- Personal Wi-Fi and a phone hotspot: sufficient for the first release.
- BLE Wi-Fi provisioning is the first implementation milestone, following the
  supplied reference's flow with Android-native adapters for our Pi image.
- QR labels and custom device pre-naming are deferred. The Pi-specific QR idea
  remains a later approach, not a prerequisite or completed first-release feature.

Still to tune:

1. Is the glasses-only/no-HR-or-Atlas warning clear enough, and should phone
   session controls always be shown or emphasized only when glasses are absent?

Android Chrome browser + BLE is the selected first-release target. No native
phone app or iPhone browser BLE support is implied by this draft.
