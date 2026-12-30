"""Offline checks for MET-01 orchestration and JFR interpretation."""

import io
import json
import unittest

from metrics_jfr import duration_ns, phase_of, percentile, stream_events, summarize, timestamp_ns
from metrics_matrix import case_matrix, phase_boundaries


def event(kind, stack, **fields):
    frames = [{"method": {"type": {"name": owner}, "name": method}} for owner, method in stack]
    return {"type": kind, "values": {"startTime": "2026-01-01T00:00:00.123456789Z",
                                     "stackTrace": {"frames": frames}, **fields}}


class MetricsMatrixTest(unittest.TestCase):
    def test_timing_precision(self):
        self.assertEqual(timestamp_ns("2026-01-01T01:00:00.123456789+01:00"),
                         timestamp_ns("2026-01-01T00:00:00.123456789Z"))
        self.assertEqual(duration_ns("PT1M2.000000003S"), 62_000_000_003)
        self.assertEqual(percentile([3, 1, 2, 4], 95), 4)

    def test_monitor_attribution_and_threshold_visibility(self):
        stack = [("a/HttpMeasurements$Call", "attempt"), ("a/RunControl", "record")]
        events = [event("jdk.JavaMonitorEnter", stack, duration="PT0.002S",
                        monitorClass={"name": "a/RunControl"}),
                  event("jdk.ObjectAllocationSample", stack, weight=4096)]
        start = timestamp_ns("2026-01-01T00:00:00Z")
        rows = summarize(events, {"execution": (start, start + 1_000_000_000)})
        monitor = next(row for row in rows if row["event"] == "jdk.JavaMonitorEnter")
        self.assertEqual(monitor["stackPhase"], "protocol-attempt")
        self.assertEqual(monitor["timePhase"], "execution")
        self.assertEqual(monitor["runControlWaitNs"], 2_000_000)
        self.assertLessEqual(2_000_000, monitor["waitP99Ns"])
        self.assertLess(monitor["waitP99Ns"], 2_002_000)
        allocation = next(row for row in rows if row["event"] == "jdk.ObjectAllocationSample")
        self.assertEqual(allocation["sampleWeightBytes"], 4096)

    def test_matrix_controls_vu_and_rate_independently(self):
        cases = case_matrix([1, 8, 64], [100, 200], [1], [1], 64, False)
        for users in (1, 8, 64):
            self.assertIn((users, 0, 1, 1, "success"), cases)
            self.assertIn((users, 100, 1, 1, "success"), cases)
        self.assertIn((64, 200, 1, 1, "success"), cases)
        self.assertNotIn((8, 200, 1, 1, "success"), cases)
        self.assertNotIn((64, 0, 1, 1, "mixed"), cases)

    def test_phase_boundaries_and_stack(self):
        self.assertEqual(phase_of([("a/RunControl", "recordIteration")]), "iteration-record")
        self.assertEqual(phase_boundaries({"executionStartEpochMs": 1, "executionEndEpochMs": 2}),
                         {"execution": [1_000_000, 2_000_000]})

    def test_overlapping_freeze_is_counted_once(self):
        start = timestamp_ns("2026-01-01T00:00:00Z")
        boundaries = {"execution": (start, start + 1_000_000_000),
                      "freeze": (start + 100_000_000, start + 200_000_000)}
        rows = summarize([event("jdk.ExecutionSample", [])], boundaries)
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["timePhase"], "freeze")

    def test_streaming_events_across_read_boundaries(self):
        items = [{"type": "sample", "values": {"text": "x" * 80000}}, {"type": "other"}]
        stream = io.StringIO(json.dumps({"recording": {"events": items}}))
        self.assertEqual(list(stream_events(stream)), items)
        with self.assertRaises(ValueError):
            list(stream_events(io.StringIO('{"recording":{"events":[{"type":')))


if __name__ == "__main__":
    unittest.main()
