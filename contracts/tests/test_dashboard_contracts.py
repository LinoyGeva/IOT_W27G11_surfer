"""Synthetic contract checks; no Firebase connection or physical-device evidence."""

import json
from pathlib import Path
import unittest

from jsonschema import Draft202012Validator, FormatChecker


CONTRACTS = Path(__file__).resolve().parents[1]
SCHEMA = json.loads((CONTRACTS / "dashboard.schema.json").read_text())
REGISTRY = json.loads((CONTRACTS / "metrics.json").read_text())
USER_ID = "00000000-0000-4000-8000-000000000001"
GROUP_ID = "00000000-0000-4000-8000-000000000002"
SESSION_ID = "00000000-0000-4000-8000-000000000003"
SAMPLE_ID = "00000000-0000-4000-8000-000000000004"
TIME = "2026-12-09T08:00:00Z"


def validator(name):
    return Draft202012Validator(
        {"$ref": "#/$defs/" + name, "$defs": SCHEMA["$defs"]},
        format_checker=FormatChecker(),
    )


class DashboardContractsTest(unittest.TestCase):
    def assert_valid(self, name, instance):
        validator(name).validate(instance)

    def assert_invalid(self, name, instance):
        self.assertFalse(validator(name).is_valid(instance), (name, instance))

    def test_schema_is_valid(self):
        Draft202012Validator.check_schema(SCHEMA)

    def test_layout_catalog_and_schema_agree(self):
        catalog = json.loads((CONTRACTS / "layouts.json").read_text())
        self.assertEqual({key: value["columns"] for key, value in catalog["breakpoints"].items()},
                         {"wide": 12, "medium": 8, "narrow": 4})
        self.assertEqual(catalog["max_widgets"], SCHEMA["$defs"]["LayoutDocument"]["properties"]["widgets"]["maxItems"])
        declared = {item["properties"]["type"]["const"] for item in SCHEMA["$defs"]["LayoutWidget"]["oneOf"]}
        self.assertEqual(set(catalog["types"]), declared)
        for key, definition in catalog["types"].items():
            with self.subTest(widget_type=key):
                self.assert_valid("LayoutWidget", {"widget_id": "synthetic-widget", "type": key, "settings": definition["settings"]})
                self.assertLessEqual(definition["min_w"], 4)
                self.assertLessEqual(definition["min_h"], definition["default_h"])

    def test_settings_inputs_reject_ownership_and_unbounded_preferences(self):
        self.assert_valid("SettingsPatch", {"expected_revision": 0, "theme": "dark"})
        self.assert_invalid("SettingsPatch", {"expected_revision": 0})
        self.assert_invalid("SettingsPatch", {"expected_revision": 0, "theme": "dark", "user_id": USER_ID})
        self.assert_invalid("SettingsPatch", {"expected_revision": -1, "speed_unit": "kmh"})
        self.assert_invalid("SharingDefaultsWrite", {"expected_settings_revision": 0, "group_ids": [GROUP_ID, GROUP_ID]})
        self.assert_valid("LayoutReset", {"expected_revision": 0})

    def test_preference_catalog_agrees_with_metric_and_role_contracts(self):
        preferences = json.loads((CONTRACTS / "preferences.json").read_text())
        data = {"schema_version": 1, "default_metrics": preferences["default_metrics"],
                "precision_by_metric": preferences["precision_by_metric"],
                "recent_window_minutes": preferences["recent_window_minutes"],
                "log_display": preferences["log_defaults"]}
        self.assert_valid("DataPreferences", data)
        self.assertTrue(set(data["default_metrics"]).issubset(REGISTRY["metrics"]))
        self.assertEqual(preferences["recent_windows"], SCHEMA["$defs"]["DataPreferences"]["properties"]["recent_window_minutes"]["enum"])
        self.assertEqual(set(preferences["speed_units"]), set(REGISTRY["metrics"]["speed"]["display_units"]))
        for context, configuration in preferences["contexts"].items():
            if context.startswith("admin_logs_"):
                self.assertEqual(configuration["roles"], ["admin"])
            if context.startswith("telemetry_live_"):
                self.assertNotIn("surfer", configuration["roles"])

    def test_registration_never_accepts_admin_or_caller_identity(self):
        profile = {"display_name": "Demo Coach", "user_type": "coach"}
        self.assert_valid("RegistrationProfile", profile)
        self.assert_valid("RegistrationProfile", dict(profile, user_type="surfer"))
        for change in ({"user_type": "admin"}, {"user_id": USER_ID}, {"head_coach": True}):
            with self.subTest(change=change):
                self.assert_invalid("RegistrationProfile", dict(profile, **change))

    def test_profile_updates_do_not_accept_role_email_or_password(self):
        self.assert_valid("ProfileUpdate", {"display_name": "Demo Surfer"})
        for field in ("user_type", "user_id", "email", "password"):
            with self.subTest(field=field):
                self.assert_invalid("ProfileUpdate", {"display_name": "Demo", field: "value"})

    def test_names_are_trimmed_and_bounded(self):
        for name in ("", " ", " Demo", "Demo ", "Demo\n", "D" * 81):
            with self.subTest(name=name):
                self.assert_invalid("DisplayName", name)
        for name in ("D", "Demo Surfer", "D" * 80):
            self.assert_valid("DisplayName", name)

    def test_membership_role_is_distinct_from_account_role(self):
        membership = {
            "user_id": USER_ID, "group_id": GROUP_ID, "user_type": "coach",
            "membership_status": "pending", "requested_at": TIME,
            "reviewed_at": None, "reviewed_by": None, "revision": 1,
        }
        self.assert_valid("Membership", membership)
        self.assert_invalid("Membership", dict(membership, user_type="admin"))
        self.assert_invalid("Membership", dict(membership, membership_status="active"))
        self.assert_valid("User", {"user_id": USER_ID, "display_name": "Demo", "user_type": "admin"})

    def test_uuid_and_full_timestamp_are_required(self):
        self.assert_valid("Uuid", USER_ID)
        self.assert_invalid("Uuid", "firebase-auth-uid")
        self.assert_valid("Timestamp", TIME)
        self.assert_valid("Timestamp", "2026-12-09T10:00:00+02:00")
        for value in ("08:00:00", "2026-12-09", "2026-12-09T08:00:00", "2026-02-30T08:00:00Z"):
            with self.subTest(value=value):
                self.assert_invalid("Timestamp", value)

    def test_open_and_ended_session_shapes(self):
        session = {
            "session_id": SESSION_ID, "user_id": USER_ID, "started_at": TIME,
            "ended_at": None, "last_received_at": None,
            "display_name": None, "sharing_revision": 0,
        }
        self.assert_valid("Session", session)
        self.assert_valid("Session", dict(session, ended_at="2026-12-09T09:00:00Z"))
        self.assert_invalid("Session", dict(session, sharing_revision=-1))

    def test_history_queries_share_uuid_and_timestamp_contracts(self):
        query = {"session_ids": SESSION_ID, "at": TIME}
        self.assert_valid("HistoryQuery", query)
        self.assert_valid("HistoryQuery", {"session_ids": SESSION_ID})
        self.assert_invalid("HistoryQuery", dict(query, at="10:00"))
        self.assert_invalid("HistoryQuery", dict(query, cursor="untyped"))
        step = dict(query, focus=SESSION_ID, direction="next")
        self.assert_valid("HistoryStepQuery", step)
        self.assert_invalid("HistoryStepQuery", dict(step, direction="forward"))
        self.assert_invalid("HistoryStepQuery", dict(step, focus="other"))

    def test_session_sharing_and_bulk_writes_restrict_identity_and_revisions(self):
        self.assert_valid("SessionSharingWrite", {"group_ids": [], "expected_revision": 0})
        self.assert_invalid("SessionSharingWrite", {"group_ids": [SESSION_ID, SESSION_ID], "expected_revision": 0})
        self.assert_invalid("SessionSharingWrite", {"group_ids": [], "expected_revision": -1})
        self.assert_invalid("SessionSharingWrite", {"group_ids": [], "expected_revision": 0, "user_id": SESSION_ID})
        self.assert_valid("SharingBulkWrite", {"group_ids": [], "preview_token": "a" * 64, "idempotency_key": SESSION_ID})
        self.assert_invalid("SharingBulkWrite", {"group_ids": [], "preview_token": "a" * 64})
        self.assert_valid("SessionCreate", {"session_id": SESSION_ID, "user_id": SESSION_ID, "started_at": TIME})
        self.assert_invalid("SessionCreate", {"session_id": SESSION_ID, "user_id": SESSION_ID, "started_at": TIME, "group_ids": []})

    def test_log_registry_and_read_write_contracts_preserve_unknown_source_values(self):
        catalog = json.loads((CONTRACTS / "logs.json").read_text())
        self.assertEqual(catalog["levels"], SCHEMA["$defs"]["LogLevel"]["enum"])
        self.assertEqual(list(catalog["components"]), SCHEMA["$defs"]["SystemLog"]["properties"]["component"]["enum"])
        source = {"log_id": SAMPLE_ID, "session_id": None, "occurred_at": TIME,
                  "producer_id": "synthetic-pi", "component": "FUTURE_SENSOR", "level": "TRACE",
                  "event_code": "SYNTHETIC_EVENT", "message": "Synthetic diagnostic", "context": {}, "stack_trace": None}
        self.assert_valid("LogInput", source)
        self.assert_invalid("LogInput", dict(source, uploaded_at=TIME))
        normalized = dict(source, uploaded_at=TIME, level="UNKNOWN", component="OTHER", context={"original_level": "TRACE", "original_component": "FUTURE_SENSOR"})
        self.assert_valid("SystemLog", normalized)
        self.assert_invalid("SystemLog", dict(normalized, _ingest_fingerprint="private"))
        self.assert_valid("LogsQuery", {"mode": "live", "levels": ""})
        self.assert_invalid("LogsQuery", {"mode": "live", "from": "10:00"})

    def test_atlas_preserves_zero_and_explicit_null(self):
        sample = {
            "sample_id": SAMPLE_ID, "session_id": SESSION_ID, "received_at": TIME,
            "trim_raw_deg": None, "heel_raw_deg": None, "sog_mps": 0,
            "latitude": 0, "longitude": 0, "heading_deg": None, "cog_deg": None,
        }
        self.assert_valid("AtlasSample", sample)
        self.assert_valid("AtlasSample", dict(sample, sog_mps=None))
        self.assert_invalid("AtlasSample", dict(sample, sog_mps="0"))
        self.assert_invalid("AtlasSample", dict(sample, latitude=91))
        self.assert_invalid("AtlasSample", dict(sample, cog_deg=2.5))
        missing = dict(sample)
        del missing["sog_mps"]
        self.assert_invalid("AtlasSample", missing)

    def test_heart_rate_accepts_multiple_numeric_rr_intervals(self):
        sample = {
            "sample_id": SAMPLE_ID, "session_id": SESSION_ID, "received_at": TIME,
            "bpm": 120, "contact_detected": None, "energy_expended_kj": None,
            "rr_intervals_ms": [501.5, 498.25, 502],
        }
        self.assert_valid("HeartRateSample", sample)
        self.assert_valid("HeartRateSample", dict(sample, rr_intervals_ms=[]))
        self.assert_invalid("HeartRateSample", dict(sample, bpm=120.5))
        self.assert_invalid("HeartRateSample", dict(sample, rr_intervals_ms=["501.5"]))

    def test_motion_nanoseconds_are_decimal_strings_and_absent_vectors_are_null(self):
        sample = {
            "sample_id": SAMPLE_ID, "session_id": SESSION_ID, "received_at": TIME,
            "acc": {"x": 0, "y": -0.5, "z": 9.81}, "gyro": None, "mag": None,
            "source_timestamp_ns": "9007199254740993", "source_clock": "device_monotonic",
        }
        self.assert_valid("MotionSample", sample)
        for value in (9007199254740993, "9e15", "12.5", "0012"):
            with self.subTest(value=value):
                self.assert_invalid("MotionSample", dict(sample, source_timestamp_ns=value))
        self.assert_invalid("MotionSample", dict(sample, acc={"x": 0, "y": 0}))

    def test_metrics_reference_existing_fields_and_storage_units(self):
        stream_types = {"atlas": "AtlasSample", "heart_rate": "HeartRateSample", "motion": "MotionSample"}
        self.assertEqual(REGISTRY["schema_version"], 1)
        self.assertEqual(REGISTRY["default_speed_unit"], "kmh")
        self.assertEqual(REGISTRY["precision"], {"minimum": 0, "maximum": 3})
        self.assertIsNone(REGISTRY["missing_value"])
        self.assertEqual(len(REGISTRY["metrics"]), 15)
        for key, metric in REGISTRY["metrics"].items():
            with self.subTest(metric=key):
                fields = metric["field"].split(".")
                properties = SCHEMA["$defs"][stream_types[metric["stream"]]]["properties"]
                self.assertIn(fields[0], properties)
                if len(fields) == 2:
                    self.assertIn(fields[1], SCHEMA["$defs"]["Vector"]["properties"])
                self.assertIn(metric["storage_unit"], metric["display_units"])
                self.assertEqual(len(metric["display_units"]), len(set(metric["display_units"])))
        self.assertEqual(REGISTRY["metrics"]["speed"]["display_units"], ["mps", "knt", "kmh"])
        self.assertEqual(REGISTRY["metrics"]["heading"]["label"], "Heading")


if __name__ == "__main__":
    unittest.main()
