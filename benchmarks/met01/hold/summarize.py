"""Summarize sampled critical-section body times in a HoldSample recording."""
import argparse
import csv
from collections import defaultdict
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    args = parser.parse_args()
    tool = Path(os.environ["JAVA_HOME"]) / "bin/jfr"
    output = subprocess.check_output([tool, "print", "--json", "--events",
                                      "blaster.MonitorBody", args.recording])
    phases = defaultdict(list)
    for event in json.loads(output)["recording"]["events"]:
        value = event["values"]
        duration = re.fullmatch(r"PT(\d+)(?:\.(\d+))?S", value["duration"])
        if not duration:
            raise ValueError(f"Unknown JFR duration {value['duration']}")
        ns = int(duration[1]) * 10**9 + int((duration[2] or "").ljust(9, "0"))
        phases[value["phase"]].append(ns)
    if not phases:
        raise ValueError("Missing monitor samples")

    writer = csv.writer(sys.stdout)
    writer.writerow(["phase", "samples", "p50_ns", "p95_ns", "p99_ns", "max_ns"])
    for phase, values in sorted(phases.items()):
        values.sort()
        quantiles = [values[math.ceil(q * len(values)) - 1] for q in (.5, .95, .99)]
        writer.writerow([phase, len(values), *quantiles, values[-1]])


if __name__ == "__main__":
    main()
