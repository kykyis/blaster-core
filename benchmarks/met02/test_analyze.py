"""Offline tests for matched-block analysis."""

import json
import math
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import analyze


def fixture(blocks=4, effect=0.1):
    for block in range(blocks):
        order = ("ABBA", "BAAB")[block % 2]
        for arm in ("AA", "AB"):
            for position, label in enumerate(order):
                candidate = arm == "AB" and label == "B"
                # A position-dependent drift is present in both matched arms.
                elapsed = 1_000_000_000
                cpu = round(100_000 * (1 + effect if candidate else 1))
                yield {
                    "session": "pilot", "block": block, "arm": arm, "order": order,
                    "position": position, "variant": "candidate" if candidate else "stock",
                    "mode": "C", "durationMs": 1000, "warmupMs": 500,
                    "users": 64, "scenarios": 1, "ratePerSecond": 0, "keys": 1,
                    "workload": "success", "actions": 1000, "successes": 1000,
                    "errors": 0, "cancelled": 0, "elapsedNs": elapsed,
                    "processCpuNs": cpu, "allocatedBytes": 100000 if not candidate else 90000,
                    "admissionP99Ns": 100, "freezeNs": 0, "gcCount": 0, "gcTimeMs": 0,
                }


def load(rows):
    return analyze.load(json.dumps(row) for row in rows)


class AnalysisTest(unittest.TestCase):
    def test_paired_effect_and_zero_metrics(self):
        blocks, orders = load(fixture())
        report = analyze.analyze(blocks, orders, 200, 17, .05)
        metrics = report["cases"][0]["metrics"]
        cpu = metrics["cpuPerAction"]
        self.assertAlmostEqual(cpu["adjustedChange"], .1)
        self.assertAlmostEqual(cpu["aaDrift"], 0)
        self.assertAlmostEqual(cpu["ci95"][0], .1)
        self.assertAlmostEqual(cpu["ci95"][1], .1)
        self.assertEqual(cpu["suggestedBalancedBlocks"], 4)
        self.assertEqual(metrics["allocationPerAction"]["adjustedChange"], -10)
        self.assertEqual(metrics["freeze"]["ci95"], [0, 0])
        self.assertEqual(set(cpu["byOrder"]), {"ABBA", "BAAB"})
        self.assertEqual(report, analyze.analyze(blocks, orders, 200, 17, .05))

    def test_matched_controls_and_stratification(self):
        rows = list(fixture(8))
        for row in rows:
            # Inject a systematic A/B bias in both arms. It should cancel.
            if row["order"][row["position"]] == "B":
                row["processCpuNs"] *= 2
        blocks, orders = load(rows)
        cpu = analyze.analyze(blocks, orders, 200, 3)["cases"][0]["metrics"]["cpuPerAction"]
        self.assertAlmostEqual(cpu["aaDrift"], 1)
        self.assertAlmostEqual(cpu["adjustedChange"], .1)

    def test_incomplete_precision(self):
        blocks, orders = load(fixture(1))
        case = analyze.analyze(blocks, orders, 100)["cases"][0]
        self.assertEqual(case["precision"], "insufficient")
        self.assertIsNone(case["metrics"]["throughput"]["ci95"])
        self.assertIsNone(case["metrics"]["cpuPerAction"]["pilotLogSd"])

    def test_invalid_data(self):
        for mutation in (
            lambda rows: rows.pop(),
            lambda rows: rows.append(rows[0]),
            lambda rows: rows[0].update(variant="candidate"),
            lambda rows: rows[0].update(actions=0),
            lambda rows: rows[0].update(successes=999),
            lambda rows: rows[0].update(processCpuNs=-1),
            lambda rows: rows[0].update(durationMs=999),
            lambda rows: rows[0].update(exitCode=1),
            lambda rows: rows[0].update(order="BAAB"),
            lambda rows: rows[0].update(cancelled=1, successes=999),
            lambda rows: rows[0].update(admissionP99Ns=True),
        ):
            rows = list(fixture())
            mutation(rows)
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                load(rows)

    def test_order_reversal(self):
        rows = list(fixture())
        for row in rows:
            if row["arm"] == "AB" and row["variant"] == "candidate" and row["order"] == "BAAB":
                row["processCpuNs"] = 90000
        blocks, orders = load(rows)
        cpu = analyze.analyze(blocks, orders, 100)["cases"][0]["metrics"]["cpuPerAction"]
        self.assertTrue(cpu["orderReversal"])
        self.assertTrue(math.isfinite(cpu["adjustedChange"]))

    def test_cli_rejects_invalid_input(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "input.jsonl"
            path.write_text("{}\n")
            run = subprocess.run([sys.executable, "-B", str(Path(analyze.__file__)), str(path)],
                                 capture_output=True, text=True)
            self.assertNotEqual(run.returncode, 0)
            self.assertIn("line 1", run.stderr)
            self.assertEqual(run.stdout, "")


if __name__ == "__main__":
    unittest.main()
