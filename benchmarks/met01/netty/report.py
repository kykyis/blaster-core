#!/usr/bin/env python3
"""Summarize Netty probe cells and extract long monitor waits from JFR."""

import csv
from datetime import datetime
import json
import os
import re
import statistics
import subprocess
import sys
from collections import defaultdict
from pathlib import Path


def timestamp(value):
    # JFR and Instant may emit nanoseconds. Python 3.9 accepts microseconds.
    return datetime.fromisoformat(re.sub(r"(\.\d{6})\d+", r"\1", value).replace("Z", "+00:00"))


def summarize(directory, name):
    cells = defaultdict(list)
    with (directory / f"{name}.csv").open(newline="") as source:
        for row in csv.DictReader(source):
            key = row["profile"], row["loops"], row["mode"]
            cells[key].append(row)

    for key, rows in cells.items():
        print("/".join(key), "n=", len(rows))
        metrics = ["callback_ns", "control_ns", "timer_lag_ns", "neighbor_ns"]
        if "cancel_ns" in rows[0]:
            metrics.append("cancel_ns")
        for metric in metrics:
            values = [int(row[metric]) for row in rows]
            print(f"  {metric}: median={statistics.median(values):g} min={min(values)} max={max(values)}")
        print("  neighbors on first loop:", sorted({int(row["neighbor_same_loop"]) for row in rows}))


def monitor_events(directory, name):
    jfr = str(Path(os.environ["JAVA_HOME"]) / "bin" / "jfr") if "JAVA_HOME" in os.environ else "jfr"
    command = [jfr, "print", "--json", "--events", "jdk.JavaMonitorEnter", "--stack-depth", "32",
               str(directory / f"{name}.jfr")]
    output = subprocess.run(command, check=True, capture_output=True, text=True).stdout
    events = json.loads(output)["recording"]["events"]
    with (directory / "monitor-events.json").open("w") as target:
        json.dump(events, target, indent=2)
        target.write("\n")
    print("JavaMonitorEnter events:", len(events))

    with (directory / f"{name}.csv").open(newline="") as source:
        trials = list(csv.DictReader(source))

    if not trials or "trial_start" not in trials[0]:
        return

    counts = defaultdict(int)
    examples = {}
    for event in events:
        values = event["values"]
        monitor = (values.get("monitorClass") or {}).get("name", "")
        if monitor != "io/blaster/core/internal/runtime/RunControl":
            continue

        event_time = timestamp(values["startTime"])
        for trial in trials:
            start = timestamp(trial["trial_start"])
            end = timestamp(trial["trial_end"])
            if start <= event_time <= end:
                key = trial["profile"], trial["loops"], trial["mode"]
                counts[key] += 1
                frames = (values.get("stackTrace") or {}).get("frames", [])
                examples[key] = [
                    f'{frame["method"]["type"]["name"]}.{frame["method"]["name"]}'
                    for frame in frames[:12]
                ]
                break

    for key in counts:
        print("RunControl waits", "/".join(key), counts[key])
        print("  stack:", " <- ".join(examples[key]))


if __name__ == "__main__":
    directory = Path(sys.argv[1])
    name = "cancel-event-loop" if (directory / "cancel-event-loop.csv").exists() else "event-loop"
    summarize(directory, name)
    monitor_events(directory, name)
