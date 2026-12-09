# Cloud service

The selected database is **Cloud Firestore** and sign-in uses **Firebase
Authentication**. The colleague owns the Android/Pi implementation and ingestion;
dashboard work must coordinate its contract without redesigning that producer.
The planned Flutter web client stays in `flutter_app/`.

Phase 0 supplies [proposed boundary models](../contracts/README.md). There is no
backend implementation, Firebase project configuration or deployed database rule
set yet. No cloud resources have been provisioned.

## Proposed Firestore mapping for review

Document identifiers below use application UUIDs. Firebase Authentication UIDs
remain separate: a server-controlled `auth_identities/{firebase_uid}` maps each
identity to one stable `user_id`. Never accept the identity mapping or account
role from a client profile update. Passwords and tokens stay outside these records.

| Document path | Contents |
| --- | --- |
| `users/{user_id}` | User profile |
| `groups/{group_id}` | Name and Head Coach UUID |
| `relations/{group_id}_{user_id}` | One membership per group/user pair |
| `sessions/{session_id}` | Session metadata and sharing revision |
| `sessions/{session_id}/atlas_samples/{sample_id}` | Atlas sample |
| `sessions/{session_id}/heart_rate_samples/{sample_id}` | Heart-rate sample |
| `sessions/{session_id}/motion_samples/{sample_id}` | Motion sample |
| `sessions/{session_id}/group_access/{group_id}` | Peer-sharing entry |
| `users/{user_id}/default_share_groups/{group_id}` | New-session sharing default |
| `user_settings/{user_id}` | Settings and settings revision |
| `users/{user_id}/layouts/{context}` | Layout and layout revision |
| `system_logs/{log_id}` | Global log, including logs without a session |

Firestore timestamps store UTC instants; the JSON adapter uses the shared
timestamp contract. Preserve sample/log IDs on retries. Duplicate IDs require
content comparison, not a blind overwrite. The field `received_at` remains Pi
reception time; `last_received_at` is nondecreasing server upload-acceptance time.

## Authorization and consistency boundary

The proposed client boundary is Firebase Authentication plus an authenticated
backend API. Direct client Firestore access stays denied. The backend must verify
tokens and enforce current membership on every private read and live delivery.
Administrative database access does not supply application authorization.

Firestore has no relational foreign keys: the backend must validate references,
account/membership roles and state transitions. Group creation, creator membership
and Head Coach assignment must commit together. Head Coach transfer, sharing
revision checks and membership removal cleanup require serialized operations.
Large sharing updates need bounded batches or a recoverable job that never
reports incomplete work as success. A saved layout cannot grant data access.

Firestore transactions can retry; keep external side effects outside transaction
callbacks. See [Firebase transaction guidance](https://firebase.google.com/docs/firestore/manage-data/transactions).
Server SDK access bypasses Firestore Security Rules, so backend authorization must
be implemented explicitly; see [Firebase access guidance](https://firebase.google.com/docs/firestore/security/rules-conditions).

## Before Phase 1 and real uploads

- Review this mapping and choose the backend runtime/hosting and API transport.
- Confirm Firebase project/emulator setup, email verification and trusted admin
  provisioning. Keep service credentials outside Git and client applications.
- Agree with the controller teammate on UUID ownership, session start/end and
  interrupted uploads, UTC clock tolerance, retry conflicts and one-time sharing
  initialization that cannot overwrite owner edits.
- Confirm Atlas direction signs and heading reference, motion event timing, and
  producer/component/level registries for logs.

The collection mapping is proposed, not a claim that the teammate has agreed to
it. Indexes, security rules, emulator checks and persistence adapters belong to
the implementation phases that introduce their queries and writes.
