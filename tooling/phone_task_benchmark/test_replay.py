"""Reporting preserves the fixed cohort, unavailable runs and failed replays."""

import copy
import unittest

from delay_sensitivity import CASES, PHASES
from replay import summarize


def metrics(calls=1):
    return {
        "goal_verified": True, "main_model_calls": calls, "fast_model_calls": 0,
        "main_tool_output_chars": 10, "fast_observation_chars": 0,
        "elapsed_ms": calls * 2000,
        "time_accounting_ms": {phase: calls * 2000 if phase == "main_model" else 0 for phase in PHASES},
        "assertion_failures": [], "timing_complete": True,
    }


def measurement():
    rows = [{"scenario": key, "read_plan": metrics(),
             "compilation": {"status": "not_compiled", "reason": "test fixture has no script"},
             "replay": None} for key in CASES]
    rows[0]["compilation"] = {"status": "compiled", "reason": None}
    rows[0]["replay"] = {**metrics(), "replay_succeeded": True, "stopped_at": None,
                         "recovery_main_model_calls": 0, "recovery_attempted": False}
    return {"schema_version": 1, "route": "replay", "main_delay_ms": 2000,
            "fast_delay_ms": 500, "rows": rows}


class ReplayReportTest(unittest.TestCase):
    def test_uncompiled_cases_remain_and_do_not_become_zero_cost_replays(self):
        data = measurement()
        before = copy.deepcopy(data)
        result = summarize(data)
        self.assertEqual(24, result["scenario_count"])
        self.assertEqual(23, len(result["not_compiled"]))
        self.assertEqual([CASES[0]], result["compiled_scenarios"])
        self.assertEqual(1, result["compiled_subset"]["replay"]["scenario_count"])
        self.assertEqual(0, result["compiled_subset"]["delta_elapsed_ms"])
        self.assertEqual(before, data)

    def test_failed_replay_stays_in_compiled_subset_and_blocks_elapsed_claim(self):
        data = measurement()
        replay = data["rows"][0]["replay"]
        replay.update(goal_verified=False, replay_succeeded=False, stopped_at=1,
                      recovery_main_model_calls=1, recovery_attempted=True,
                      assertion_failures=["original checkpoint is not satisfied"])
        result = summarize(data)["compiled_subset"]
        self.assertEqual(1, result["scenario_count"])
        self.assertEqual([CASES[0]], result["failed_goals"])
        self.assertFalse(result["eligible_for_elapsed_comparison"])
        self.assertIsNone(result["delta_elapsed_ms"])

    def test_missing_or_duplicate_case_cannot_shrink_the_cohort(self):
        for change in (lambda rows: rows.pop(), lambda rows: rows.append(copy.deepcopy(rows[0]))):
            data = measurement()
            change(data["rows"])
            with self.assertRaises(ValueError):
                summarize(data)

    def test_ledger_mismatch_is_rejected_and_unknown_is_preserved(self):
        data = measurement()
        data["rows"][0]["replay"]["elapsed_ms"] += 1
        with self.assertRaisesRegex(ValueError, "reconcile"):
            summarize(data)
        data = measurement()
        data["rows"][0]["replay"].update(elapsed_ms=None, time_accounting_ms=None, timing_complete=False)
        result = summarize(data)["compiled_subset"]
        self.assertIsNone(result["replay"]["elapsed_ms"])
        self.assertIsNone(result["delta_elapsed_ms"])


if __name__ == "__main__":
    unittest.main()
