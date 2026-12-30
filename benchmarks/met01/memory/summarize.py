#!/usr/bin/env python3
"""Summarize memory probes without discarding the original per-JVM output."""

import argparse
import json
import re
from pathlib import Path


def summarize(path):
    text = path.read_text()
    fields = dict(re.findall(r"(\w+)=([\w.,-]+)", text))
    required = ("keys", "distribution", "status", "scenarios", "first_bytes", "filled_heap",
                "baseline_heap", "frozen_heap", "released_heap", "on_bytes_per_action",
                "on_bytes_per_second", "freeze_allocated_bytes", "sampled_freeze_heap_peak")
    if any(field not in fields for field in required):
        raise ValueError(f"Incomplete probe: {path}")

    def number(field):
        return float(fields[field].replace(",", "."))

    keys = int(number("keys"))
    scenarios = int(number("scenarios"))
    active_keys = 1 if fields.get("lazy") == "true" else keys
    first_actions = scenarios * active_keys
    baseline = number("baseline_heap")

    return {
        "file": str(path),
        "keys": keys,
        "scenarios": scenarios,
        "distribution": fields["distribution"],
        "status": fields["status"],
        "filled_keys": active_keys,
        "histograms_after_fill": active_keys * (scenarios + 1),
        "histogram_estimate_bytes": int(number("histogram_estimate_bytes")),
        "first_bytes_per_action": number("first_bytes") / first_actions,
        "warm_on_bytes_per_action": number("on_bytes_per_action"),
        "warm_off_bytes_per_action": number("off_bytes_per_action"),
        "warm_on_bytes_per_second": number("on_bytes_per_second"),
        "warm_on_ns": int(number("on_ns")),
        "warm_off_ns": int(number("off_ns")),
        "filled_retained_delta_bytes": int(number("filled_heap") - baseline),
        "frozen_retained_delta_bytes": int(number("frozen_heap") - baseline),
        "released_retained_delta_bytes": int(number("released_heap") - baseline),
        "freeze_allocated_bytes": int(number("freeze_allocated_bytes")),
        "sampled_freeze_heap_peak_bytes": int(number("sampled_freeze_heap_peak")),
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("directories", type=Path, nargs="+")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    paths = [path for directory in args.directories for path in sorted(directory.glob("*.txt"))
             if path.name != "environment.txt"]
    results = [summarize(path) for path in paths]
    if not results:
        raise ValueError("No probes found")
    args.output.write_text(json.dumps(results, indent=2) + "\n")


if __name__ == "__main__":
    main()
