"""Regression cases for pilot sizing and launch verification."""
import json
from pathlib import Path
import unittest

from analyze import analyze, load
from verify import pilot_size


class PilotTest(unittest.TestCase):
    def test_sizing_uses_raw_forks(self):
        lines = (Path(__file__).parent / "review/pilot.jsonl").read_text().splitlines()
        saved = analyze(*load(lines), minimum_effect=.05)
        self.assertEqual(10, pilot_size(lines, saved))
        for key in ("cpuPerAction", "throughput"):
            saved["cases"][0]["metrics"][key]["suggestedBalancedBlocks"] = 4
        with self.assertRaisesRegex(ValueError, "differs"):
            pilot_size(lines, saved)
        other = [json.dumps(dict(json.loads(line), users=256)) for line in lines]
        with self.assertRaisesRegex(ValueError, "profile"):
            pilot_size(other, analyze(*load(other), minimum_effect=.05))
