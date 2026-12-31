"""Check counterbalancing and deterministic replay of the planned fork order."""
from collections import Counter
import unittest

from series import plan


class DesignTest(unittest.TestCase):
    def test_matched_schedule(self):
        cases = [dict(users=users, scenarios=4, ratePerSecond=0, workload="success")
                 for users in (64, 256)]
        forks = list(plan(cases, 4, 17, "pilot"))
        self.assertEqual(forks, list(plan(cases, 4, 17, "pilot")))
        self.assertNotEqual(forks, list(plan(cases, 4, 18, "pilot")))
        self.assertEqual(64, len(forks))
        for case in cases:
            rows = [r for r in forks if r["users"] == case["users"]]
            self.assertEqual(Counter(ABBA=16, BAAB=16), Counter(r["order"] for r in rows))
            self.assertEqual(Counter(AA=2, AB=2), Counter(r["arm"] for r in rows[::8]))
            for i in range(4):
                block = [r for r in rows if r["block"] == i]
                self.assertEqual(8, len(block))
                self.assertEqual(1, len({r["order"] for r in block}))
                self.assertEqual(2, sum(r["variant"] == "candidate" for r in block))
                for r in block:
                    candidate = r["arm"] == "AB" and r["order"][r["position"]] == "B"
                    self.assertEqual("candidate" if candidate else "stock", r["variant"])


if __name__ == "__main__":
    unittest.main()
