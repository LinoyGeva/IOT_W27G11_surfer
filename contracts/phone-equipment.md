# Phone equipment setup — Android Chrome prototype

Status: implemented; local checks and four native Pi checks passed on 2026-12-27. The user reported the published phone page works; separate per-device and cancellation results remain unmeasured. The [BLE transport contract](wifi-provisioning.md) owns GATT UUIDs, framing, encrypted pairing, reply limits and lease ownership. This document owns equipment commands, readiness, draft recovery and Finish. Android Wi-Fi remained manual during this checkpoint; the user then requested a separate phone Wi-Fi provisioning phase. No device-owner/system-app provisioning was performed by this checkpoint.

## Scope and ownership

A verified surfer opens **Connect a device** in Android Chrome, connects to the Pi and authorizes its protected setup channel. Three independent cards expose Glasses, Atlas and HR band, in any order. The Pi scans and connects using its existing adapters; the phone does not receive sensor streams or relay telemetry. Names/service hints produce candidates, never automatic selection. The current Pi recording account stays unchanged; this checkpoint does not transfer the browser account or add phone recording controls. Initial Android permissions and the approved test-only Bluetooth pairing may still use the Pi screen. Production headless authorization, QR and custom names remain deferred.

`HubEquipment` owns one application-scoped Maverick SDK/HUD instance and sensor readiness. The Pi Activity attaches UI listeners without owning/disconnecting that SDK. `LiveSensorService` remains the sole HR/Atlas acquisition owner. An enabled `PhoneSetupService` maintains equipment monitoring independently of Activity visibility; closing the browser leaves that service enabled. Monitoring updates readiness without recording samples. Process restart never starts recording.

## Commands and snapshots

Commands retain version 1, canonical UUID request IDs and the 4,096-byte limit. Common keys are `version`, `request_id`, `op`; exact additional fields are below. Unknown fields/types are rejected.

| Operation | Additional fields | Result |
| --- | --- | --- |
| `scan_equipment` | `kind` | Bounded Pi BLE scan for `GLASSES`, `ATLAS` or `HR`. |
| `connect_equipment` | `kind`, `address` | Connect only a matching candidate returned by this lease’s scan. |
| `remove_equipment` | `kind` | Remove this source from the working configuration; does not unbond Android devices. |
| `finish_equipment` | `review_token` | Recheck reviewed readiness, require one connected source and save equipment without starting a session. |
| `cancel_equipment` | None | Stop pending work and restore the pre-edit equipment selections. |

The protected reply adds an `equipment` object beside the existing Wi-Fi `status`:
version, sequence, request ID, state (`IDLE`, `SCANNING`, `CONNECTING`, `READY`, `ERROR`, `SAVED`), kind, safe error, candidates, three distinct sources, `session_open`, `wifi_connected`, `can_continue`, `review_token`, and `recovery_failed`. The public info attribute adds only `equipment_supported: true`, with no addresses/account data.

Protected readiness also includes `configuration_pending` (unfinished equipment
draft or recording setup lock) and nullable `surfer_signed_in` (current cached
Pi account presence; null means an older/unspecified adapter). These expose no
account identity or token, and do not promise successful cloud authorization.
The phone explicitly explains either recording blocker. Wi-Fi uses the separate
[current connection card](wifi-provisioning.md#states-retries-and-cleanup) before
Continue and final review. Finishing equipment does not sign in a surfer.

Candidates contain kind, uppercase Bluetooth address, bounded name and RSSI. Scans run eight seconds, return at most 16 deduplicated matching candidates and bound UTF-8 names to 48 bytes. A connection has a 30-second deadline. Selecting the same address for different source roles is rejected. Real profiles/SDK handshakes must succeed: a candidate advertisement alone never means connected. `connected` and `data_available` are distinct. HR/Atlas can be subscribed while waiting for valid samples; silence retains their existing 15-second timeout/retry behavior. Glasses readiness comes from the SDK, without claiming a motion capture stream.

Live source snapshots are rebuilt from the hub on each protected read; the operation sequence describes command progress, not a durable sensor event log. Browser polling is quiet, does not flicker busy indicators, clears private state on disconnect and rejects replies from old connections. Reconnect reads actual Pi state.

`PhoneProvisioning` shares a bounded ID namespace across Wi-Fi and equipment. Identical retries do not repeat side effects; changed content or reuse across operation families returns `ID_CONFLICT`. One asynchronous operation runs at a time. A lease permits 30 ordinary operations, reserving two additional IDs for the Wi-Fi/equipment cancel operations. Each cancel affects its named subsystem. The standalone Wi-Fi engine retains its own internal limit; this shared transport limit applies first.

## Editing, recording and recovery

Equipment mutation is rejected while any session is open, including paused, or an account/recording operation is pending. Configuring live equipment requires Mock data off. Before its first edit, the Pi durably checkpoints previous sensor addresses/names, SDK glasses target and glasses-disabled flag in private equipment preferences. Recording Start and glasses gestures are blocked during an unfinished edit; the Pi UI reports that setup must be finished or cancelled. Existing recording identity, timestamps and upload queue are untouched.

Selections apply through the existing adapters before Finish. A short browser disconnect retains this phone’s lease and pending work for the transport’s 120-second grace. Cancel, lease expiry and unfinished app restart restore the saved baseline; OS connections then reconnect on a best-effort basis. No new samples or session are fabricated. Successful Finish clears the checkpoint. A failed restoration remains visible as `recovery_failed` and keeps recording blocked until a successful cancellation or explicit reviewed Finish. Radio availability can prevent immediate physical reconnection; restored settings are not a promise of an already-ready link.

Finish requires at least one currently connected source. The review token is an optimistic-concurrency digest of selected addresses, connection/data readiness and Wi-Fi state; it is not an authentication credential. Changed readiness returns `CONFIGURATION_CHANGED` rather than accepting an out-of-date acknowledgement.

## Review and warnings

Find/connect actions show progress/errors without limitation warning sheets. Continue is disabled until at least one real connection is present. Review summarizes all three sources and Pi Wi-Fi. Only **Finish equipment setup** displays a single combined acknowledgement when limitations apply:

- Missing glasses: no surfer HUD/gesture controls; this checkpoint still requires Pi buttons to control a session without glasses.
- Missing HR/Atlas: those measurements will not be recorded or displayed; glasses alone do not create them.
- Connected HR/Atlas without fresh readings: measurements begin only when valid data arrives.
- No validated Pi Wi-Fi: no live upload; bounded local buffering can stop capture when full, retaining saved records; connect Wi-Fi later to upload.
- Failed restoration: saving confirms the actual connections currently shown.

The Pi rechecks state when accepting Finish. Wi-Fi internet access is not backend/account authorization; this BLE feature does not claim cloud readiness. Saving equipment never starts, pauses, resumes or ends a recording.

## Verification

Pure fixtures cover authorization, strict fields, open-session guards, candidate selection, retries/conflicts, cancellation/late callbacks, Finish readiness/review races, cross-family IDs and maximum UTF-8 reply size. Flutter fixtures cover three distinct sources, explicit selection, one-source continuation, warning timing/acknowledgement, 390px layout and disconnect cleanup. Native SDK lifecycle checks recreate/close the optional Pi Activity without recording or radio discovery. Real phone/Pi pairing and selection, cancellation restoration, concurrent source sampling and actual wearer acceptance need separate hardware evidence; local tests do not establish those results.

Debug/release/test APKs built; 112 JVM tests passed with one opt-in integration test skipped. Flutter analysis was clean, 136 tests passed, and the web release build passed. Four native Pi tests passed: two HUD renderer cases, isolated injected pause/resume/paused-swipe persistence, and the shared SDK owner through Pi Activity recreation/closure. Normal data stayed empty, with all five original account/sensor preference files identical after these native checks. The app and approved Hosting-only page were installed/published; served JavaScript matched the tested bundle.

The user reported the phone feature works. Exact per-device results were not recorded, so this does not establish all three physical source handshakes, sustained samples, cancel/restart restoration or optical timing. A final explicit-connect retry correction was debug/JVM-tested after the installed APK; its installation/runtime review is carried into the next Wi-Fi phase. Private evidence and APK hashes are under `local_data/phone-setup/equipment-20261227/`.

During the later status-card review, the Pi explicitly reported “Configure a
surfer before starting a live recording.” Its current-project saved credentials
were empty and no equipment draft was pending; no cause for the earlier sign-out
was established. After the user signed in on the Pi, a private backup showed an
open recording, so the update was held until they ended it normally. The final
update preserved the newly saved credentials and selections; Pi UI showed Ready
to record with Start enabled. The user subsequently confirmed the red recording
dot appeared and the session ended normally. Phone account handover is still
not implemented. See the
[Wi-Fi follow-up](wifi-provisioning.md#status-card-follow-up--2026-12-27) for the
owning verification record.
