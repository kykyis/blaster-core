"""Offline checks for the follow-up heuristic and archived report format."""
import unittest

import series


class SeriesTest(unittest.TestCase):
    def setUp(self):
        # A/A is flat. Only success rises in both orders.
        self.values = [(110 if after else 100, 100) for _, _, _, after in series.design()]

    def test_follow_up_is_descriptive(self):
        signal = series.follow_up_signal(self.values)
        self.assertTrue(signal["run_conditional_pair"])
        self.assertFalse(signal["metrics"]["cancellation"]["stable_adverse"])
        self.assertIn("heuristic", signal["interpretation"])
        self.assertIn(signal["interpretation"], series.report(self.values))

    def test_positive_omissions_can_hide_an_order_reversal(self):
        values = [(price if after else 100, 100)
                  for group, _, _, after in series.design()
                  for price in [130 if group % 2 else 95]]
        signal = series.follow_up_signal(values)
        self.assertGreater(min(signal["metrics"]["success"]["leave_one_group_out_ratios"]), 1)
        self.assertFalse(signal["run_conditional_pair"])

    def test_archived_format_preserves_numbers(self):
        current = series.follow_up_signal(self.values)
        del current["interpretation"]
        self.assertEqual(current, series.follow_up_signal(self.values, legacy=True))
        self.assertNotIn(series.INTERPRETATION, series.report(self.values, legacy=True))


if __name__ == "__main__":
    unittest.main()
