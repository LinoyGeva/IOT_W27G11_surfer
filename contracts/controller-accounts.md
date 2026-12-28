# Phone assignment of a Pi recording account

Implemented 2026-12-27; local authorization and UI tests pass. Current-surfer phone assignment and recording acceptance on the Pi are recorded below (2026-12-28). This contract owns account assignment; [Wi-Fi](wifi-provisioning.md) and [equipment](phone-equipment.md) own their respective commands.

## User flow

Android Chrome uses the existing verified dashboard login. Find Pi connects over BLE, authorizes the protected channel and assigns the current surfer without a second login. Coaches select an approved surfer from their nested groups first. Admins can select any surfer in the database, including surfers without groups, from a separate assignment directory. The backend rechecks authorization on every assignment. Phone internet is required to obtain authorization; Pi internet is optional. Neither browser passwords nor Firebase refresh tokens are sent to the Pi.

Same-surfer reconnect preserves an open session. Different-surfer handover warns about an active or paused session; confirmation ends/saves it normally before changing identity. Declining keeps it unchanged. Idle handover is automatic. Queued recordings retain their original owner and grant, independent of the current surfer.

Finish saves reviewed equipment and returns Home. Surfers retain the BLE recording/paused indicator in the header, including away from setup. It indicates Pi capture, not confirmed cloud delivery. After disconnection its state is unknown. Coaches and admins see a successful setup confirmation without session status; Finish releases the phone BLE connection so another Pi can be configured for another surfer. Each Pi keeps its assignment. The next setup requires a fresh surfer selection. This is sequential setup, not simultaneous fleet monitoring.

## Trust and protocol

The Pi has a stable UUID and Android Keystore P-256 private key. The server private signing key is the Firebase secret `HUB_SIGNING_KEY_B64`; only public EC SPKI `HUB_SIGNING_PUBLIC_KEY` belongs in client configuration. Preserve this key across deployments. Changing trust keys requires coordinated migration of existing grants and APKs.

Protected BLE operations: `prepare_surfer_login {user_id}`, `connect_surfer {grant:{payload,signature},confirm_end}`, `cancel_surfer_login {}`. Version 1, UUID request IDs, strict bounded JSON and idempotent request ledger apply. A lease shares 29 ordinary and three cancellation IDs across account, equipment and Wi-Fi operations. Challenges expire after 120 seconds on the Pi monotonic clock.

The Pi-signed challenge payload contains exactly `version, project_id, device_id, nonce, target_user_id, current_user_id, active_grant_id, last_sequence, setup_sequence, session_state`. Its envelope also carries public SPKI. Persistent increasing setup_sequence prevents delayed unseen challenges replacing newer pending handovers. POST `/controller/handoffs` requires the existing Firebase ID token and the signed challenge. Surfers may assign only themselves; coaches require approved common group membership. Admins may assign any surfer without a membership requirement. All target accounts must be verified and enabled. GET `/controller/surfers` is a verified-admin-only, paginated assignment directory exposing only surfer UUID and display name, including ungrouped surfers. Global session/history read access is separately enforced by the session APIs; assignment does not grant owner-only mutation rights. Device enrollment pins its public key. Repeated identical challenges return the same grant; conflicts fail.

Server-signed grant envelope `{payload,signature}` encodes base64url UTF-8 JSON and DER ECDSA/SHA256. Claims are exactly `version, project_id, device_id, nonce, grant_id, user_id, uid, email, issued_at, reuse, previous_grant_id, previous_sequence, upload_token`. The Pi verifies the pinned server key and challenge binding offline. Acceptance proof is device-signed and relayed to POST `/controller/handoffs/commit` by phone or Pi. Pending grants do not retire the previous grant until acceptance. Accepted grants remain valid for buffered recording despite later coach membership changes; new assignment requires fresh membership. Device/grant revocation and target disabled status remain enforced.

## Upload authority and persistence

SQLite recording_bindings atomically binds session_id to grant_id and per-grant increasing sequence at session start. recording_grant_counters survive queue cleanup. Encrypted private preferences preserve scoped grants referenced by pending recordings, including across signout. The Keystore private key never leaves Android. Unreadable account storage fails closed. Legacy unbound recordings require their original authenticated owner; a stored UUID supplies no authority.

Controller upload bearer is `avhub.<grantUUID>.<sequence>.<sessionUUID>.<uploadToken>.<signature>`. The Pi signs UTF-8 newline-joined fields: `aerovision-upload-v1`, grant UUID, decimal sequence, session UUID, HTTP method, controller request path, lowercase SHA256 hex of the exact UTF-8 HTTP body. Signature is base64url DER ECDSA/SHA256. Tokens alone cannot upload. These credentials cannot access dashboard APIs. Retired grants accept only sequences at or below their accepted handover cutoff. Immutable sequence slots prevent binding another session to the same sequence. Existing immutable sample/session retry rules still apply.

[Firestore design](firestore.md) owns cloud storage. Direct Firestore client access stays denied. Production headless pairing/QR remains deferred; Android authenticated first-use pairing confirmation is testing-only. Synthetic tests do not establish physical interruption or power-loss behavior.

## Installed current-surfer acceptance (2026-12-28)

The updated debug APK and matching API/Hosting release were installed/deployed to
aerovision-iot. Hosting entry and hashed JavaScript matched the built artifacts.
A stopped-session guard found a healthy empty SQLite queue; private app data was
backed up before update. Android time was synchronized through its alarm service
and checked within one second of host UTC. Existing ownership/licensing and
credentials were retained; no factory reset or manual Pi surfer login was used.

The user confirmed automatic assignment from the already signed-in surfer phone,
Finish returning Home, Recording/red-dot feedback, Paused/amber feedback, resume,
and paused-swipe end/gray-circle with the header clearing. SQLite snapshots
confirmed the same session ID/start time across pause/resume and a device-grant
binding. Trusted read-only cloud verification confirmed the expected surfer,
network-calibrated start/end and accepted real Atlas data. The upload queue cleared
without authorization blocks; acknowledged closed local rows were removed by the
existing retention rule. This is a real single-surfer/Atlas bench result, not a
claim about all sensor streams, sustained timing, power loss or cross-owner
handover. Coach assignment of the existing surfer is verified below. Admin directory
access, sequential multiple-Pi assignment and cross-owner backlog still have
synthetic authorization/UI coverage; their physical acceptance is pending.

Same-surfer reauthorization was also confirmed over BLE with Pi Wi-Fi off and
phone internet on. A second, independently identified live session was started
online, continued through Pi Wi-Fi loss, paused and ended offline, then uploaded
its saved end and Atlas data after reconnection. Before reconnect, the cloud end
was unset; after reconnect, the same session/owner had ended_at09:31:50.215418Z
and last_received_at09:33:29.611Z. No uploader code change or queue deletion was
needed. An earlier visually reported offline-start attempt had no second durable
row/counter or cloud evidence, so it is not counted as accepted. Pure offline
start after reconnect/setup, offline reboot and physical cross-owner handover
remain separate unverified cases.

## Coach device-setup acceptance (2026-12-28)

The existing coach Linoy Geva has one approved group. On Android Chrome, the user
confirmed the grouped surfer selector, selecting Shelly and connecting the Pi
without a second Pi login. Trusted read-only server inspection confirmed a
coach-authenticated handover request targeting Shelly's application UUID. Finish
returned Home with a successful connection confirmation and no Recording/Paused
badge, as required. This checks assigning the already-connected surfer on one
Pi; it does not establish different-owner handover, coach live-view rendering or
sequential setup of multiple physical Pis.

The coach account remains a coach. A separate synthetic administrator fixture
was subsequently provisioned in the real project on explicit user request through
the trusted production admin script with matching project confirmation. Its email
verification flag was set administratively for testing; this is not evidence of
mailbox ownership verification. Normal Firebase sign-in and backend /me confirmed
admin/verified status, and the admin-only assignment directory returned the
project's surfer without requiring group membership. Fixture credentials remain
outside Git. The user subsequently confirmed admin device pairing works. Global admin
session reading is a separate policy described in the Firestore design and log
catalogue. Secure or remove the live fixture after testing.
