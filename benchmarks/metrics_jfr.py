"""Summarize MET-01 JFR events without treating sampled allocations as exact counts."""

import argparse
import collections
import datetime
import json
import re
import subprocess
from pathlib import Path


EVENTS = (
    "jdk.JavaMonitorEnter,jdk.ExecutionSample,jdk.NativeMethodSample,"
    "jdk.ObjectAllocationSample,jdk.GarbageCollection,jdk.GCPhasePause,"
    "jdk.CPULoad,jdk.GCHeapSummary"
)


def timestamp_ns(value):
    """Parse JFR's ISO timestamps, preserving nanoseconds and timezone offsets."""
    match = re.fullmatch(r"(.*?)(?:\.(\d{1,9}))?(Z|[+-]\d\d:\d\d)", value)
    if not match:
        raise ValueError(f"Invalid JFR timestamp {value!r}")
    base, fraction, zone = match.groups()
    stamp = datetime.datetime.fromisoformat(base + ("+00:00" if zone == "Z" else zone))
    seconds = int(stamp.timestamp())
    return seconds * 1_000_000_000 + int((fraction or "").ljust(9, "0"))


def duration_ns(value):
    if not value:
        return 0
    match = re.fullmatch(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?", value)
    if not match:
        raise ValueError(f"Invalid JFR duration {value!r}")
    hours, minutes, seconds = match.groups()
    from decimal import Decimal
    return (int(hours or 0) * 3600 + int(minutes or 0) * 60) * 1_000_000_000 + int(
        Decimal(seconds or "0") * 1_000_000_000
    )


def frames(values):
    trace = values.get("stackTrace") or {}
    result = []
    for frame in trace.get("frames", []):
        method = frame.get("method") or {}
        owner = (method.get("type") or {}).get("name", "")
        result.append((owner.replace(".", "/"), method.get("name", "")))
    return result


def phase_of(stack):
    """Classify by the innermost relevant method in the recorded stack."""
    fallback = "outside-run-control"
    for owner, method in stack:
        if owner.endswith("/HttpMeasurements$Call"):
            if method == "attempt":
                return "protocol-attempt"
            if method == "finish":
                return "protocol-finish"
        if owner.endswith("/HttpMeasurements") and method == "start":
            return "protocol-start"
        if owner.endswith("/RunControl"):
            phase = {
                "record": "action-record",
                "recordIteration": "iteration-record",
                "admit": "admission",
                "freezeIfDue": "freeze",
                "finish": "cleanup",
            }.get(method)
            if phase:
                # HTTP calls may enter RunControl before the HTTP caller appears.
                if fallback == "outside-run-control":
                    fallback = phase
            elif fallback == "outside-run-control":
                fallback = "other:" + method
    return fallback


def percentile(values, percentile_value):
    if not values:
        return None
    values = sorted(values)
    index = max(0, (len(values) * percentile_value + 99) // 100 - 1)
    return values[index]


def summarize(events, boundaries=None):
    """Boundaries map phase names to [start epoch ns, end epoch ns)."""
    groups = {}
    monitor_durations = collections.defaultdict(collections.Counter)
    boundaries = boundaries or {}

    def time_phase(stamp):
        # Freeze can occur inside execution. Assign each event once, to the
        # most specific window, irrespective of dictionary insertion order.
        for name, (start, end) in sorted(boundaries.items(), key=lambda item: item[1][1] - item[1][0]):
            if start <= stamp < end:
                return name
        return "outside-measured-phases" if boundaries else "whole-recording"

    for event in events:
        kind = event["type"]
        values = event["values"]
        stamp = timestamp_ns(values["startTime"])
        period = time_phase(stamp)
        stack = frames(values)
        phase = phase_of(stack)
        key = (period, kind, phase)
        row = groups.setdefault(key, {"events": 0})
        row["events"] += 1
        if kind == "jdk.JavaMonitorEnter":
            duration = duration_ns(values.get("duration"))
            row["waitNs"] = row.get("waitNs", 0) + duration
            # Keep bounded histograms instead of retaining every event.
            shift = max(0, duration.bit_length() - 11)
            upper = ((duration + (1 << shift) - 1) >> shift) << shift
            monitor_durations[key][upper] += 1
            monitor = values.get("monitorClass") or {}
            if isinstance(monitor, dict) and monitor.get("name", "").replace(".", "/").endswith("/RunControl"):
                row["runControlMonitorEvents"] = row.get("runControlMonitorEvents", 0) + 1
                row["runControlWaitNs"] = row.get("runControlWaitNs", 0) + duration
        elif kind == "jdk.ObjectAllocationSample":
            row["sampleWeightBytes"] = row.get("sampleWeightBytes", 0) + int(values.get("weight", 0))
        elif kind in ("jdk.GarbageCollection", "jdk.GCPhasePause"):
            row["durationNs"] = row.get("durationNs", 0) + duration_ns(values.get("duration"))
        elif kind == "jdk.CPULoad":
            for field in ("jvmUser", "jvmSystem", "machineTotal"):
                if field in values:
                    row[field + "Sum"] = row.get(field + "Sum", 0) + values[field]
        elif kind == "jdk.GCHeapSummary":
            heap = int(values.get("heapUsed", 0))
            row["heapUsedMaxBytes"] = max(row.get("heapUsedMaxBytes", 0), heap)

    for key, durations in monitor_durations.items():
        total = sum(durations.values())
        for quantile in (95, 99):
            rank = (total * quantile + 99) // 100
            seen = 0
            for upper, count in sorted(durations.items()):
                seen += count
                if seen >= rank:
                    groups[key][f"waitP{quantile}Ns"] = upper
                    break
    return [
        {"timePhase": period, "event": kind, "stackPhase": phase, **row}
        for (period, kind, phase), row in sorted(groups.items())
    ]


def stream_events(stream):
    """Decode one JFR JSON event at a time with a bounded input buffer."""
    decoder = json.JSONDecoder()
    buffer = ""
    while '"events"' not in buffer:
        chunk = stream.read(65536)
        if not chunk:
            raise ValueError("Missing JFR events")
        buffer += chunk
        if len(buffer) > 65536:
            raise ValueError("Unexpected JFR JSON header")
    buffer = buffer.split('"events"', 1)[1]
    while "[" not in buffer:
        chunk = stream.read(65536)
        if not chunk:
            raise ValueError("Missing JFR event array")
        buffer += chunk
    buffer = buffer.split("[", 1)[1]
    while True:
        buffer = buffer.lstrip(" \t\r\n,")
        if buffer.startswith("]"):
            return
        try:
            event, end = decoder.raw_decode(buffer)
        except json.JSONDecodeError:
            chunk = stream.read(65536)
            if not chunk:
                raise ValueError("Truncated JFR JSON")
            buffer += chunk
            if len(buffer) > 16 * 1024 * 1024:
                raise ValueError("JFR event exceeds 16 MiB")
            continue
        yield event
        buffer = buffer[end:]


def analyze(recording, output, boundaries=None, jfr="jfr"):
    # Keep only the original recording and the bounded summary.
    command = [jfr, "print", "--json", "--stack-depth", "64", "--events", EVENTS, str(recording)]
    with subprocess.Popen(command, stdout=subprocess.PIPE, text=True) as process:
        try:
            groups = summarize(stream_events(process.stdout), boundaries)
            process.stdout.read()
        except BaseException:
            process.kill()
            raise
        if process.wait():
            raise RuntimeError("jfr print failed")
    result = {
            "notes": [
                "JavaMonitorEnter only records waits meeting the configured threshold; absence does not prove no contention.",
                "Execution samples and allocation weights are estimates, not exact CPU time or allocation counts.",
                "Events are attributed by start time; waits spanning a boundary are assigned to their starting phase.",
                "Wait percentiles use upper histogram bounds with at most approximately 0.1% quantization.",
                "Runner epoch boundaries have millisecond resolution. Freeze uses its monotonic duration and "
                "the midpoint of its final epoch millisecond, so attribution has approximately ±1 ms uncertainty.",
            ],
            "boundariesEpochNs": boundaries or {},
            "groups": groups,
    }
    Path(output).write_text(json.dumps(result, indent=2) + "\n")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    analyze(args.recording, args.output)
