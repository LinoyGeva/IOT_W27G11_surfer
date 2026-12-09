# Data contracts

Phase 0 introduces proposed dashboard JSON models in
[dashboard.schema.json](dashboard.schema.json) and a shared
[metric registry](metrics.json). They are preparation for implementation, not a
deployed API, database migration or agreed Pi upload contract. Use a schema
fragment such as `dashboard.schema.json#/$defs/AtlasSample` to validate a model.
Authentication and Firestore integration decisions live in the
[backend guide](../cloud/README.md).

The schema defines account/profile inputs, groups, memberships, session records,
three sample streams and API errors. It validates shapes only; membership state
transitions, session time ordering, ownership and permissions require server-side
checks. Registration never accepts an admin role or caller-selected user UUID.
Profile updates accept only the display name. Trim names before validation.

The metric registry owns display keys, labels, source fields, units and precision
limits. Speed conversions use m/s × 3.6 for km/h and m/s × 3600 / 1852 for knots.
Heel and trim wrap to [-180, 180) for display only. These transforms do not change
stored values. Heading retains the controller field name `heading_candidate_deg`.
Consumers must reject non-finite JSON numbers rather than replace them with zero.

Nullable sample fields are present with `null` when missing. Zero remains a value.
Motion vectors may independently be null; a non-null vector has all three axes.
Nanosecond source timestamps cross JSON as decimal strings, independently of UTC.
Firestore timestamp conversion belongs to the persistence adapter; JSON uses full
timestamps with offsets, normalized to UTC for storage. No website simulator or
telemetry generation is included. All test fixtures are synthetic; live, replay
and synthetic input provenance must remain distinguishable in producer code and
evidence without adding an unagreed field to the Pi payload.

## Verification

From the repository root, using Python 3.9 or later and `uv`:

```sh
uv run --no-project --python python3 --with-requirements contracts/requirements-test.txt python -m unittest discover -s contracts/tests -v
```

Checks cover schema validity, identity/profile input restrictions, full timestamps,
zero versus missing values, optional motion vectors, nanosecond precision and
metric references. They do not establish Firebase authorization, hardware behavior
or agreement with the controller teammate. Endpoint models for later phases will
be added with their implementation rather than treated as already complete.
