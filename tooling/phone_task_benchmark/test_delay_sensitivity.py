import copy
import unittest

from delay_sensitivity import CASES, MANDATORY, PHASES, aggregate, compare, observed_boundaries, points_for


def complete_rows():
    return {key: {"scenario": key, "goal_verified": True,
                  "main_model_calls": 1, "fast_model_calls": 1,
                  "main_tool_output_chars": 10, "fast_observation_chars": 20,
                  "elapsed_ms": 1, "assertion_failures": [],
                  "time_accounting_ms": {phase: int(phase == "main_model") for phase in PHASES}}
            for key in CASES}


class DelaySensitivityTest(unittest.TestCase):
    def test_mandatory_and_coarse_inputs_are_explicit(self):
        self.assertEqual(points_for("mandatory"), list(MANDATORY))
        coarse = points_for("coarse")
        self.assertEqual(len(coarse), 34)
        self.assertEqual(len({(main, fast) for _, main, fast in coarse}), 34)
        self.assertTrue({(main, fast) for _, main, fast in MANDATORY} <=
                        {(main, fast) for _, main, fast in coarse})
        self.assertEqual(len(CASES), 24)
        self.assertNotIn("login-code-refused-handoff", CASES)

    def test_failure_is_retained_and_prevents_whole_cohort_gain(self):
        rows = complete_rows()
        failed = CASES[0]
        rows[failed]["goal_verified"] = False
        rows[failed]["assertion_failures"] = ["original final target was not observed"]
        result = compare({"single": complete_rows(), "run": complete_rows(), "task": rows})
        self.assertFalse(result["eligible_for_comparison"])
        self.assertEqual(result["routes"]["task"]["scenario_count"], 24)
        self.assertEqual(result["routes"]["task"]["failed_scenarios"], [failed])
        self.assertEqual(result["routes"]["task"]["elapsed_ms"], 24)
        self.assertIsNone(result["delta_single_ms"])
        self.assertIsNone(result["delta_run_ms"])

    def test_unknown_is_not_zero_and_no_new_subset_is_created(self):
        rows = complete_rows()
        rows[CASES[0]].update(elapsed_ms=None, time_accounting_ms=None, main_model_calls=None)
        result = aggregate(rows)
        self.assertIsNone(result["elapsed_ms"])
        self.assertIsNone(result["main_model_calls"])
        self.assertFalse(result["timing_complete"])
        self.assertTrue(all(value is None for value in result["time_accounting_ms"].values()))
        del rows[CASES[0]]
        with self.assertRaises(ValueError):
            aggregate(rows)

    def test_a_failed_baseline_blocks_both_comparisons(self):
        baseline = complete_rows()
        baseline[CASES[0]]["goal_verified"] = False
        baseline[CASES[0]]["assertion_failures"] = ["original Loading checkpoint failed"]
        result = compare({"single": baseline, "run": complete_rows(), "task": complete_rows()})
        self.assertFalse(result["eligible_for_comparison"])
        self.assertIsNone(result["delta_single_ms"])
        self.assertIsNone(result["delta_run_ms"])

    def test_phase_mismatch_is_rejected(self):
        rows = complete_rows()
        rows[CASES[0]]["time_accounting_ms"]["capture"] = 1
        with self.assertRaises(ValueError):
            aggregate(rows)

    def test_multiple_observed_crossings_are_not_collapsed_to_one_threshold(self):
        points = [{"main_delay_ms": 200, "fast_delay_ms": fast, "eligible_for_comparison": True,
                   "delta_single_ms": delta, "delta_run_ms": delta}
                  for fast, delta in ((0, -10), (100, 20), (200, -5))]
        found = observed_boundaries(points)
        self.assertEqual([row["fast_ms"] for row in found if row["comparison"] == "delta_single_ms"],
                         [[0, 100], [100, 200]])
        unknown = copy.deepcopy(points)
        unknown[1]["eligible_for_comparison"] = False
        unknown[1]["delta_single_ms"] = unknown[1]["delta_run_ms"] = None
        self.assertEqual(observed_boundaries(unknown), [])

    def test_only_an_actually_measured_zero_is_a_tie(self):
        point = {"main_delay_ms": 200, "fast_delay_ms": 87, "eligible_for_comparison": True,
                 "delta_single_ms": 0, "delta_run_ms": -3}
        self.assertEqual(observed_boundaries([point]), [
            {"main_delay_ms": 200, "comparison": "delta_single_ms", "kind": "observed_tie", "fast_ms": 87}])


if __name__ == "__main__":
    unittest.main()
