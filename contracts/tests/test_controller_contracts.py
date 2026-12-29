"""Wire-shape checks only; these tests do not execute the Pi, queue or backend."""

from copy import deepcopy
from datetime import datetime
import json
from pathlib import Path
import unittest

from jsonschema import Draft202012Validator, FormatChecker
from referencing import Registry, Resource


CONTRACTS = Path(__file__).resolve().parents[1]
SCHEMA = json.loads((CONTRACTS / "controller.schema.json").read_text())
DASHBOARD = json.loads((CONTRACTS / "dashboard.schema.json").read_text())
EXAMPLE = json.loads((CONTRACTS / "fixtures/controller-offline.json").read_text())
REGISTRY = Registry().with_resources([
    (SCHEMA["$id"], Resource.from_contents(SCHEMA)),
    ("https://aerovision.local/contracts/dashboard.schema.json", Resource.from_contents(DASHBOARD)),
])


def validator(name):
    return Draft202012Validator(
        {"$ref": SCHEMA["$id"] + "#/$defs/" + name},
        registry=REGISTRY, format_checker=FormatChecker(),
    )


def instant(value):
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


class ControllerContractsTest(unittest.TestCase):
    def test_proposed_schema_and_all_example_payloads_validate(self):
        Draft202012Validator.check_schema(SCHEMA)
        for key, definition in [("start", "SessionStart"), ("end", "SessionEnd"),
                                ("start_ack", "SessionAck"), ("end_ack", "SessionAck")]:
            validator(definition).validate(EXAMPLE[key])
        for batch in EXAMPLE["batches"]:
            validator("SampleBatch").validate(batch)
        for receipt in EXAMPLE["batch_acks"]:
            validator("SampleBatchAck").validate(receipt)
        Draft202012Validator(
            {"$ref": "https://aerovision.local/contracts/dashboard.schema.json#/$defs/LogInput"},
            registry=REGISTRY, format_checker=FormatChecker(),
        ).validate(EXAMPLE["diagnostic_log"])

    def test_capture_state_is_explicit_sequenced_and_cannot_select_server_time(self):
        state = {"contract_version": 1, "session_id": EXAMPLE["start"]["session_id"],
                 "state_sequence": 1, "state": "paused", "changed_at": EXAMPLE["start"]["started_at"]}
        validator("SessionState").validate(state)
        for fields in [{"state_sequence": 0}, {"state": "ended"}, {"uploaded_at": state["changed_at"]}]:
            self.assertFalse(validator("SessionState").is_valid(dict(state, **fields)))
        validator("SessionStateAck").validate({"contract_version": 1, "session_id": state["session_id"],
            "operation": "state", "state_sequence": 1, "state": "paused", "accepted_at": state["changed_at"]})

    def test_controller_cannot_select_owner_sharing_or_server_times(self):
        cases = [("SessionStart", EXAMPLE["start"]), ("SessionEnd", EXAMPLE["end"]),
                 ("SampleBatch", EXAMPLE["batches"][0])]
        for name, payload in cases:
            for key in ["user_id", "firebase_uid", "group_ids", "last_received_at", "uploaded_at"]:
                with self.subTest(definition=name, field=key):
                    self.assertFalse(validator(name).is_valid(dict(payload, **{key: "untrusted"})))

    def test_version_uuid_full_dates_and_explicit_end_reason_are_required(self):
        for name, payload in [("SessionStart", EXAMPLE["start"]), ("SessionEnd", EXAMPLE["end"]),
                              ("SampleBatch", EXAMPLE["batches"][0])]:
            self.assertFalse(validator(name).is_valid(dict(payload, contract_version=2)))
            self.assertFalse(validator(name).is_valid(dict(payload, session_id="in-memory-session-1")))
        self.assertFalse(validator("SessionStart").is_valid(dict(EXAMPLE["start"], started_at="08:00")))
        self.assertFalse(validator("SessionEnd").is_valid(dict(EXAMPLE["end"], reason="wifi_lost")))
        for reason in ["user_stop", "process_interrupted", "storage_error"]:
            validator("SessionEnd").validate(dict(EXAMPLE["end"], reason=reason))

    def test_stream_selects_existing_sensor_schema_without_renaming_fields(self):
        for batch in EXAMPLE["batches"]:
            for other in EXAMPLE["batches"]:
                if batch["stream"] != other["stream"]:
                    self.assertFalse(validator("SampleBatch").is_valid(dict(batch, samples=other["samples"])))
        batch = deepcopy(EXAMPLE["batches"][0])
        batch["samples"][0]["heading"] = batch["samples"][0].pop("heading_deg")
        self.assertFalse(validator("SampleBatch").is_valid(batch))

    def test_batches_are_bounded_and_do_not_accept_server_sample_times(self):
        payload = deepcopy(EXAMPLE["batches"][0])
        for samples in [[], payload["samples"] * 51]:
            self.assertFalse(validator("SampleBatch").is_valid(dict(payload, samples=samples)))
        payload["samples"][0]["uploaded_at"] = "2026-12-13T08:05:02Z"
        self.assertFalse(validator("SampleBatch").is_valid(payload))

    def test_receipts_require_ids_binding_and_acceptance_time(self):
        receipt = EXAMPLE["batch_acks"][0]
        for key in ["batch_id", "session_id", "stream", "accepted_at", "accepted_ids", "existing_ids"]:
            changed = dict(receipt)
            del changed[key]
            self.assertFalse(validator("SampleBatchAck").is_valid(changed))
        self.assertFalse(validator("SampleBatchAck").is_valid(dict(receipt, accepted_ids=[])))
        self.assertFalse(validator("SampleBatchAck").is_valid(dict(receipt, accepted_ids=receipt["accepted_ids"] * 2)))
        validator("SampleBatchAck").validate(dict(receipt, accepted_ids=[], existing_ids=receipt["accepted_ids"]))

    def test_example_stops_before_reconnection_and_uploads_after_end(self):
        self.assertEqual(EXAMPLE["input_mode"], "synthetic")
        start, end = EXAMPLE["start"], EXAMPLE["end"]
        self.assertLess(instant(end["ended_at"]), instant(EXAMPLE["start_ack"]["accepted_at"]))
        for batch, receipt in zip(EXAMPLE["batches"], EXAMPLE["batch_acks"]):
            self.assertEqual(batch["session_id"], start["session_id"])
            for field in ["session_id", "stream", "batch_id"]:
                self.assertEqual(batch[field], receipt[field])
            ids = [row["sample_id"] for row in batch["samples"]]
            acknowledged = receipt["accepted_ids"] + receipt["existing_ids"]
            self.assertEqual(len(acknowledged), len(set(acknowledged)))
            self.assertEqual(set(ids), set(acknowledged))
            self.assertGreater(instant(receipt["accepted_at"]), instant(EXAMPLE["end_ack"]["accepted_at"]))
            for sample in batch["samples"]:
                self.assertEqual(sample["session_id"], batch["session_id"])
                self.assertLessEqual(instant(start["started_at"]), instant(sample["received_at"]))
                self.assertLessEqual(instant(sample["received_at"]), instant(end["ended_at"]))
        self.assertEqual(EXAMPLE["batches"][0]["samples"][0]["sog_mps"], 0)
        self.assertIsNone(EXAMPLE["batches"][0]["samples"][0]["trim_raw_deg"])
        self.assertIsInstance(EXAMPLE["batches"][2]["samples"][0]["source_timestamp_ns"], str)


if __name__ == "__main__":
    unittest.main()
