# Phone-managed Pi setup — interface proposal

**Status: draft for user review. Not implemented.** This file owns the proposed
setup experience and its acceptance criteria. It does not replace the implemented
[controller contract](../contracts/controller-integration.md),
[database design](../contracts/firestore.md), or sensor packet specifications.

## 1. Agreed direction

- Add **Connect a device** to the signed-in surfer dashboard menu.
- First release: **Android phone, Chrome browser, existing HTTPS dashboard**.
  Do not require a separate installed phone app for this release.
- Phone → Pi uses **BLE**. Pi → glasses, Atlas and HR band uses the existing
  Pi Bluetooth adapters. The phone does not become a sensor receiver or relay
  their telemetry during recording.
- Set up the devices in the supplied diagram's order: connect Pi → Pi scans →
  user selects devices → Pi connects → configure or skip Pi Wi-Fi → finish.
- Transfer the signed-in surfer's application UUID automatically, with verified
  authorization. Do not ask the surfer to enter a UUID or another password.
- Allow recording with one of HR/Atlas, with an explicit limitation warning.
- Allow Pi Wi-Fi to be skipped. Show offline/buffer limitations when the user
  presses **Finish configuration**. Wi-Fi can be added after the session to upload.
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
           2. Connect equipment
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
4. On first use, verify physical possession using a proposed setup QR/code
   printed on the Pi enclosure. It is a product commissioning credential,
   unrelated to Android/ADB wireless-debugging codes. Remember authorization
   for later visits; do not repeat first-use setup every time.
5. Automatically obtain the current verified surfer from backend `/me` and
   authorize its application UUID on this Pi. Display the surfer's name and a
   confirmed result, without displaying or editing UUIDs.
6. Enable **Continue** only after the Pi confirms the account binding.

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

Three fixed cards, in this order:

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

**Continue** may move to Wi-Fi with missing equipment. This is navigation, not
acceptance of missing-data limitations. Show ordinary status inline now; show
the explicit limitation acknowledgement only when Finish is pressed.

Recommended first-release completion policy, open to tuning:

- Glasses must be ready, because session controls and display use the glasses.
- At least one of HR/Atlas must provide usable data.
- Both HR and Atlas ready: full source setup.
- Exactly one ready: allowed after the final warning is acknowledged.
- Neither ready, or glasses unavailable: Finish is blocked with **Fix equipment**.

Do not manufacture missing values, save zeros as replacement samples, or label
synthetic fixtures as connected equipment. If other streams are introduced,
list them explicitly in the review; “one sensor” here means one of HR/Atlas.

### Step 3 — Pi Wi-Fi, with an explicit offline option

Heading: **Connect the Pi to Wi-Fi**. Explain: “Wi-Fi enables live upload and
sync. You can record offline and connect Wi-Fi after your session.”

- Ask the Pi to scan for networks; show the networks visible to the Pi, not a
  phone scan. Include **Refresh** and **Add hidden network**.
- Select SSID, enter password with a reveal toggle, then **Connect Pi**.
  The browser cannot retrieve a phone's saved Wi-Fi password automatically.
- Show association, internet check, and backend authorization as separate
  progress/results. An SSID connection alone does not mean live delivery works.
- First release proposal: personal WPA2/WPA3 and explicitly acknowledged open
  networks supported by the Pi. Enterprise/campus certificate networks and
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
Glasses       Ready · battery reported by glasses
Atlas         Ready
Heart rate    Not selected                        [Edit]
Live upload   Unavailable                         [Edit Wi-Fi]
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
| Both sensors, glasses, live upload ready | Save the confirmed configuration, then show Ready. |
| Only HR ready | Show missing-Atlas warning; allow explicit continuation. |
| Only Atlas ready | Show missing-HR warning; allow explicit continuation. |
| Live upload unavailable; recording identity valid | Show offline/buffer warning; allow explicit continuation. |
| One sensor plus no live upload | One combined warning sheet covering both limitations. |
| Clock time unverified | Include an additional warning that timestamps use the Pi date and will be marked unverified, following the existing clock contract. |
| No usable sensor, glasses unavailable, invalid identity, full/unhealthy storage, or lost phone–Pi link | Do not finish; identify the blocking item and give its repair action. |

Example final warning, for Atlas-only/offline setup:

> **Finish with limited recording?**
>
> - Only Atlas data will be recorded and shown. Heart rate will be unavailable.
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

One acknowledgement covers the actual combined limitations. Go back preserves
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

## 4. Wi-Fi and upload after a session

From **Connect a device → Saved Pi → Wi-Fi & uploads**:

1. Reconnect over BLE and confirm the existing authorized surfer/device binding.
2. Show pending uploads, remaining buffer and the current network.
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
- Issue only controller ingestion/upload authority for that surfer, with
  revocation and renewal. No administrator keys, user passwords, or the browser's
  long-lived Firebase refresh token are copied to the Pi.
- The browser keeps Firebase Authentication. The current Pi/backend Firebase
  sign-in flow needs an explicit extension; UUID transfer alone cannot replace it.
- If both devices are fully offline and this surfer has never been authorized
  on this Pi, initial account authorization cannot complete. Previously confirmed
  local ownership/configuration remains usable offline under the existing policy.
- Reconnecting the same authorized surfer refreshes management access; it must
  not invoke the current explicit-login “end paused session” behavior.
- Changing surfer requires a deliberate handover with no open session. Pending
  records keep their original owner and are never relabeled. Proposed first
  release: resolve the previous surfer's pending uploads before ownership transfer.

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
| Read upload status | Counts, acknowledgement progress, storage and actionable error; no raw sensor history over this setup channel. |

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

1. **Feasibility and interface contract:** prove Android Chrome ↔ Pi advertising/
   GATT, simultaneous equipment connections, secure account handoff with Pi
   offline, and headless Wi-Fi/first pairing on the chosen Android image. Record
   explicit blockers; do not call a simulated result hardware verification.
2. **UI prototype:** add surfer-only navigation and all screens using an explicit
   synthetic Pi adapter; review wording, layouts, warning timing and recovery.
   A developer fixture must never appear as a real configured Pi.
3. **Pi discovery and authorization:** implement management ownership, account
   handoff, request/retry/status contract and reconnect tests in isolation.
4. **Equipment setup:** remote Pi scans, explicit selection, readiness and safe
   draft/confirmed configuration; preserve existing recording and HUD behavior.
5. **Wi-Fi, buffer and Finish:** headless network control, real capacity reporting,
   fresh warning evaluation, explicit acknowledgement and durable completion.
6. **Upload later and end-to-end review:** offline recording, later Wi-Fi upload,
   phone disconnect, app refresh, concurrent phones, account mismatch, full buffer,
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
- Missing one source shows its precise recording/display limitations only on
  Finish acknowledgement; missing both cannot be acknowledged away.
- Skipping Wi-Fi has no premature modal; Finish shows no-live and bounded-buffer
  consequences, combined with any missing-source/time warnings.
- Network connection without backend authorization never claims live upload ready.
- Finalized setup survives phone disconnection and Pi app restart, while recording
  itself remains OFF after restart under the existing recovery policy.
- Add Wi-Fi after a session without a sensor rescan; upload and acknowledge the
  original queued records without changing owner/IDs/time provenance.
- Radio/permission failure, stale review, wrong account and failed network setup
  preserve valid selections and existing data, and offer a relevant repair action.
- No credentials in logs/URLs/Firestore, no direct Firestore client access, no
  silent queue deletion, and no normal dependence on the Pi screen or ADB.

## 9. Items for your tuning

1. Keep **glasses required, at least one of HR/Atlas required** for Finish?
2. Is the combined Finish warning wording/acknowledgement strong enough?
3. Is a printed first-use Pi setup QR/code acceptable, avoiding a Pi-screen prompt?
4. Is blocking surfer handover until previous uploads are resolved acceptable?
5. Are personal Wi-Fi and a phone hotspot sufficient for the first release,
   or is campus/enterprise Wi-Fi required immediately?

Android Chrome browser + BLE is the selected first-release target. No native
phone app or iPhone browser BLE support is implied by this draft.
