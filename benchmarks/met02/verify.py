"""Cross-check raw JVM outputs against schedules and summaries before review."""
import json
from pathlib import Path
import sys

from analyze import load


def require(condition, label):
    if not condition:
        raise ValueError(label)


def verify(directory, inputs):
    plan = json.loads((directory / "plan.json").read_text())
    require(plan["inputs"] == inputs, f"{directory} classpath")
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
        require(Path(cmd[5].split(":")[0]).name == planned["variant"], path)
        require(cmd[6] == "io.blaster.core.run.MetricsDiagnostic", path)
        expected = [raw[k] for k in ("mode", "users", "durationMs", "keys", "scenarios",
                                      "workload", "ratePerSecond", "warmupMs")]
        require(cmd[7:] == list(map(str, expected)), path)
        require(all(row[k] == v for k, v in raw.items()), path)
        require(all(row[k] == v for k, v in planned.items()), path)
        require(row["mode"] == "C" and row["keys"] == 1 and row["freezeNs"] > 0, path)
    print(f"{directory.name} PASS, {len(lines)} forks")


if __name__ == "__main__":
    root = Path(sys.argv[1])
    pilot = root / "pilot"
    reference = json.loads((pilot / "plan.json").read_text())["inputs"]
    verify(pilot, reference)
    for name in ("main1", "main2", "secondary"):
        verify(root / "evaluation" / name, reference)
