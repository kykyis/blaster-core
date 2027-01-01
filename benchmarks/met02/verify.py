"""Cross-check raw JVM outputs against schedules and summaries before review."""
import argparse
import json
import os
from pathlib import Path

import published
from analyze import analyze, load
from series import plan as schedule

PRIMARY = dict(users=64, scenarios=4, ratePerSecond=0, workload="success")


def require(condition, label):
    if not condition:
        raise ValueError(label)


def verify(directory, inputs, expected_schedule=None):
    plan = json.loads((directory / "plan.json").read_text())
    require(plan["inputs"] == inputs, f"{directory} classpath")
    if expected_schedule is not None:
        require(plan["schedule"] == expected_schedule, f"{directory} unexpected schedule")
    lines = (directory / "forks.jsonl").read_text().splitlines()
    load(lines)
    require(len(lines) == len(plan["schedule"]), f"{directory} count")
    require((directory / "complete.txt").read_text().strip() == f"{len(lines)} verified JVMs",
            f"{directory} completion")
    for index, (line, planned) in enumerate(zip(lines, plan["schedule"])):
        path = directory / f"{index:04}"
        row = json.loads(line)
        require(row["index"] == index and row["exitCode"] == 0, path)
        raw = json.loads(path.with_suffix(".out").read_text())
        metadata = json.loads(path.with_suffix(".json").read_text())
        cmd = metadata["command"]
        require(cmd[1:5] == ["-Xms1g", "-Xmx1g", "-XX:+UseG1GC", "-cp"], path)
        require(Path(cmd[5].split(os.pathsep, 1)[0]).name == planned["variant"], path)
        require(cmd[6] == "io.blaster.core.run.MetricsDiagnostic", path)
        expected = [raw[k] for k in ("mode", "users", "durationMs", "keys", "scenarios",
                                      "workload", "ratePerSecond", "warmupMs")]
        require(cmd[7:] == list(map(str, expected)), path)
        require(all(row[k] == v for k, v in raw.items()), path)
        require(all(row[k] == v for k, v in planned.items()), path)
        require(row["mode"] == "C" and row["keys"] == 1 and row["freezeNs"] > 0, path)
        require((row["durationMs"], row["warmupMs"]) == (2000, 1500), path)
    return lines


def pilot_size(lines, saved):
    report = analyze(*load(lines), minimum_effect=.05)
    case, = report["cases"]
    require(case["case"] == dict(PRIMARY, keys=1) and case["sessions"] == {"pilot": 4},
            "Unexpected primary pilot profile")
    require(report == saved, "pilot.json differs from raw pilot")
    required = max(case["metrics"][key]["suggestedBalancedBlocks"]
                   for key in ("throughput", "cpuPerAction"))
    return 2 * ((required + 3) // 4)


def check_run(root, size_only=False):
    pilot = root / "pilot"
    inputs = json.loads((pilot / "plan.json").read_text())["inputs"]
    lines = verify(pilot, inputs, list(schedule([PRIMARY], 4, 92026, "pilot")))
    count = pilot_size(lines, json.loads((root / "pilot.json").read_text()))
    if size_only:
        print(count)
        return
    evaluation = root / "evaluation"
    require(int((evaluation / "blocks-per-session.txt").read_text()) == count, "Wrong session size")
    primary = []
    for name, seed in (("main1", 62001), ("main2", 62002), ("secondary", None)):
        expected = list(schedule([PRIMARY], count, seed, name)) if seed else None
        rows = verify(evaluation / name, inputs, expected)
        if expected:
            primary.extend(rows)
        check_summary(evaluation, name, rows)
    require(primary == (evaluation / "primary.jsonl").read_text().splitlines(), "Primary concatenation")
    check_summary(evaluation, "primary", primary)
    published.check()
    print("Published tables PASS (committed evidence)")


def check_summary(directory, name, rows):
    saved = json.loads((directory / f"{name}.json").read_text())
    require(saved == analyze(*load(rows)), f"{name} summary differs from raw forks")
    print(f"{name} PASS, {len(rows)} forks")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--size-only", action="store_true")
    args = parser.parse_args()
    check_run(args.root, args.size_only)
