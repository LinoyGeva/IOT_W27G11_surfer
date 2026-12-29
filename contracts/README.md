# Data contracts

The [Wi-Fi provisioning prototype](wifi-provisioning.md) defines the implemented
command engine, Android GATT/Wi-Fi boundary and browser integration, including
debug-only pairing authorization and pending headless/runtime checks. It does
not alter recording/upload identity.

The [phone equipment contract](phone-equipment.md) defines the Glasses/Atlas/HR
selectors, Pi-owned discovery, readiness, draft restoration and reviewed Finish.
Wi-Fi remains manual and the current Pi surfer identity is unchanged.

The [current Firestore database design](firestore.md) is the canonical storage
reference: actual document paths/fields, backend writers, identity mapping,
sharing initialization, private receipts/jobs, read behavior and known gaps.
It is audited against the implementation, not a proposal for a separate
controller-owned database. Indexes/rules remain in their linked Firebase files.

The dashboard JSON models live in
[dashboard.schema.json](dashboard.schema.json) and a shared
[metric registry](metrics.json). Account, group, Settings and session-browsing API inputs validate against
this schema. Telemetry field shapes are implemented; their physical interpretation
still requires controller-teammate confirmation. Local Pi ingestion is implemented and
verified with real HR/Atlas over direct Wi-Fi to the demo emulators, without ADB.
Online uploads require explicit project configuration; unconfigured builds remain
disabled. Use a schema
fragment such as `dashboard.schema.json#/$defs/AtlasSample` to validate a model.
Authentication and Firestore integration decisions live in the
[backend guide](../cloud/README.md).

The separate [controller integration contract](controller-integration.md) records
the tap-to-record decision, durable local capture, offline synchronization,
implemented defaults, remaining decisions and staged verification. Its
[wire schema](controller.schema.json) references the existing sensor definitions;
the [synthetic exchange](fixtures/controller-offline.json) demonstrates stopping
offline and acknowledging buffered records afterward. Checkpoint 9B validates these
wire shapes on the demo-emulator upload API. Checkpoint 9C implements the Pi's
local recorder/outbox; 9D adds authenticated emulator synchronization with
persisted requests and receipt-checked consumption. Kotlin-generated synthetic
start/end/sample payloads are checked against these same schemas.
Online upload routes are separately gated as described in the controller
contract. The contract test loader
resolves both schemas locally without network access. Runtime ownership,
timestamp ordering, duplicate IDs and complete receipt membership are enforced
and tested in backend/Pi code, not by JSON Schema alone. Current evidence and
remaining physical tests are linked from the controller contract.

These JSON schemas cover boundary models and are not a complete physical
Firestore schema; private receipts and workflow fields are documented in the DB
design. The schema defines account/profile inputs, groups, memberships, session records,
three sample streams and API errors. It validates shapes only; membership state
transitions, session time ordering, ownership and permissions require server-side
checks. Registration never accepts an admin role or caller-selected user UUID.
Profile updates accept only the display name. Trim names before validation.
Membership responses include `revision`; review, withdrawal and leave operations
require `expected_revision` so stale dialogs cannot act on a resubmitted request.
Group names contain 1–100 trimmed characters. Invitations expire after 24 hours
and are invalidated when the Head Coach changes.

The [preference catalog](preferences.json) owns default metrics/precision, chart
windows, log display defaults and permitted layout contexts. The backend returns
role-filtered options to the client so it does not maintain a second catalog.
Settings edits compare `expected_revision`; sharing defaults use
`expected_settings_revision` against the same document revision. Log preferences
are admin-only and sharing defaults are surfer-only. Settings never grant data
access or overwrite explicit widget configurations. Layout reset advances its
own revision instead of deleting it and reusing an old version number. Layout defaults and widget constraints live in the shared
[layout catalog](layouts.json). Missing documents return default widgets at
revision 0; explicit saved empty layouts remain empty.

The metric registry owns display keys, labels, source fields, units and precision
limits. Speed conversions use m/s × 3.6 for km/h and m/s × 3600 / 1852 for knots.
Heel and trim wrap to [-180, 180) for display only. These transforms do not change
stored values. The application uses `heading_deg` consistently. Heading reference,
heel/trim signs and motion event timing still require controller confirmation.
Consumers must reject non-finite JSON numbers rather than replace them with zero.

Nullable sample fields are present with `null` when missing. Zero remains a value.
Motion vectors may independently be null; a non-null vector has all three axes.
Nanosecond source timestamps cross JSON as decimal strings, independently of UTC.
Firestore timestamp conversion belongs to the persistence adapter; JSON uses full
timestamps with offsets, normalized to UTC for storage. The website generates no measurements; a separate, guarded emulator-only
[fixture producer](../cloud/README.md#synthetic-telemetry-review) supplies synthetic
review samples. All test fixtures are synthetic; live, replay
and synthetic input provenance must remain distinguishable in producer code and
evidence without adding an unagreed field to the Pi payload.

Layout writes use `LayoutWrite`/`LayoutDocument`, typed `LayoutWidget` settings
and `LayoutCell` geometry. Ownership/context authorization, unique widget IDs,
complete non-overlapping arrangements, registry units/metrics and document size
are checked server-side in addition to shape validation. Bindings are logical
focus/selection slots, never private session UUIDs or arbitrary endpoints. Saved
widget settings are explicit; preferences initialize new widgets. See the
[editor persistence guide](../cloud/README.md#layout-editor).

Session sharing uses `SessionSharingWrite`/`SharingState`, `SharingSelection`,
`SharingPreview`, `SharingBulkWrite` and `SharingJob`. Input lists use the shared
UUID-only `ShareGroupIds` shape; an empty list is valid. Preview and commit bind an
explicit group selection to completed targets and revisions, with idempotent job
submission. Public job models exclude target internals. `SessionCreate` is an
internal-only immutable creation input; the demo uploader instead accepts
`SessionStart` and resolves the owner from authentication. Sharing
initialization, authorization, conflict and cleanup semantics are maintained in the
[backend sharing guide](../cloud/README.md#session-sharing).

## Verification

From the repository root, using Python 3.9 or later and `uv`:

```sh
uv run --no-project --python python3 --with-requirements contracts/requirements-test.txt python -m unittest discover -s contracts/tests -v
```

Checks cover schema validity, identity/profile input restrictions, full timestamps,
zero versus missing values, optional motion vectors, nanosecond precision and
metric references, plus agreement between the layout catalog and widget schemas. They do not establish Firebase authorization, hardware behavior
or agreement with the controller teammate. Session browsing uses `SessionFilters`, `SessionRename` and `SessionMetadata`.
Metadata wraps the unchanged `Session` record with its public owner, current
matching group badges, capability hints and server-derived upload health. These
hints never replace backend checks. Session list cursors are filter-bound and may
continue after an empty page; filtering must not terminate pagination early.
Live queries use `LiveQuery`, `LiveSessionIds`, `SamplesQuery`, `SampleCursor`
and `SeriesQuery`; latest values follow `LatestSnapshot`, `LatestMetric` and
`StreamStatus`. Times retain native stored precision. Raw pages order by full
received time plus sample UUID. Series retain first/last/min/max sample references
and gap markers; their declared units are storage units. Numeric cards use the
independent latest original stream samples, never aggregated chart values.
Every read and live invalidation enforces current authorization, including all
sessions in a multi-surfer request.
Historical viewing initializes with `HistoryManifest`, recording versions and the
shared `StreamPolicies`. The current client batches raw pages and computes local
playback and full-range charts; server equivalents use `HistoryQuery`/`HistorySnapshot` and
`HistoryStepQuery`/`HistoryStepResult`. Snapshots share latest-stream models;
`availability: stale` explicitly suppresses historical numbers beyond stream age
limits. Cursor authorization, ended state, full-date positive overlap and
inclusive range checks belong to the backend. Equal-time samples resolve by ID;
steps advance distinct sample instants. See the
[playback guide](../cloud/README.md#historical-playback).
Endpoint models for later phases will
be added with their implementation rather than treated as already complete.

Admin logging adds `LogInput`, `SystemLog`, `LogsQuery`, `LogsPage`, `LogPosition`
and `LogCursor`. The shared [log registry](logs.json) owns levels, proposed
component names and bounded-view limits. Unknown source values map to
`UNKNOWN`/`OTHER` with their originals retained in context. Components still
require controller agreement. `LogInput` deliberately excludes `uploaded_at`;
the trusted backend assigns the original server acceptance time and preserves it
on identical retries. Log content is plain text/JSON, never HTML. Native timestamp
tuples plus UUIDs preserve paging precision; cursor binding, normalization,
idempotency and admin authorization require backend checks. Query/recovery
semantics and synthetic review commands live in the
[backend log guide](../cloud/README.md#admin-logs).

- [Phone controller accounts](controller-accounts.md): signed BLE handover, offline upload authority and sequential coach setup.

- [Physical session controls](physical-controls.md): button/LED logic, proposed wiring and pending Android driver/bench work.

- [Logging catalogue and policy](logging.md): what is stored today, proposed event types/triggers/messages, upload gaps and retention proposals.
- Admin session browsing includes all groups/surfers, with Ungrouped fallback, through read-only `/session-groups`, `/surfers` and session APIs; coach/surfer restrictions and owner-only writes are preserved.
