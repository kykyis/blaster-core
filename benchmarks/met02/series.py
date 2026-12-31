"""Run preplanned matched blocks in fresh JVMs after both correctness probes pass."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import random
import subprocess
import sys
import time

from analyze import validate

HERE = Path(__file__).resolve().parent
MAIN = "io.blaster.core.run.MetricsDiagnostic"
FLAGS = ["-Xms1g", "-Xmx1g", "-XX:+UseG1GC"]


def plan(cases, blocks, seed, session):
    rng = random.Random(seed)
    schedules = []
    for case in cases:
        order = ["ABBA", "BAAB"] * (blocks // 2)
        rng.shuffle(order)
        first = ["AA", "AB"] * (blocks // 2)
        rng.shuffle(first)
        for block, (sequence, arm) in enumerate(zip(order, first)):
            schedules.append((block, case, sequence, arm))
    rng.shuffle(schedules)
    for block, case, order, first in schedules:
        for arm in (first, "AA" if first == "AB" else "AB"):
            for position, label in enumerate(order):
                variant = "candidate" if arm == "AB" and label == "B" else "stock"
                yield dict(session=session, block=block, order=order, arm=arm,
                           position=position, variant=variant, **case)


def hashes(build):
    files = set()
    for path in (build / "diagnostic.cp").read_text().strip().split(os.pathsep):
        p = Path(path)
        if p.is_file():
            files.add(p)
        elif p.is_dir():
            files.update(f for f in p.rglob("*") if f.is_file())
    for directory in ("stock", "candidate", "source", "probes", "cancel"):
        files.update(p for p in (build / directory).rglob("*") if p.is_file())
    return {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(files)}


def run(args, schedule):
    build = args.build.resolve()
    if (build / "correctness.txt").read_text().strip() != "PASS":
        raise ValueError("Both arms must pass correctness before timing")
    out = args.output.resolve()
    out.mkdir()
    cp = (build / "diagnostic.cp").read_text().strip()
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java")
    inputs = hashes(build)
    metadata = dict(seed=args.seed, schedule=schedule, host=platform.platform(), cpu=os.cpu_count(),
                    cooldown=args.cooldown, inputs=inputs, command=sys.argv, started=time.time())
    (out / "plan.json").write_text(json.dumps(metadata, indent=2) + "\n")
    with (out / "forks.jsonl").open("x") as stream:
        for index, fork in enumerate(schedule):
            if index:
                time.sleep(args.cooldown)
            stem = out / f"{index:04}"
            full_cp = os.pathsep.join([str(build / fork["variant"]), cp])
            settings = dict(mode="C", users=fork["users"], durationMs=args.duration, keys=1,
                            scenarios=fork["scenarios"], workload=fork["workload"],
                            ratePerSecond=fork["ratePerSecond"], warmupMs=args.warmup)
            cmd = [java, *FLAGS, "-cp", full_cp, MAIN, *map(str, settings.values())]
            meta = dict(command=cmd, started=time.time(), load=os.getloadavg())
            stem.with_suffix(".json").write_text(json.dumps(meta, indent=2) + "\n")
            with stem.with_suffix(".out").open("w") as log, stem.with_suffix(".err").open("w") as err:
                result = subprocess.run(cmd, stdout=log, stderr=err, timeout=90, check=True)
            data = json.loads(stem.with_suffix(".out").read_text())
            if any(data[k] != v for k, v in settings.items()):
                raise ValueError(f"{stem} mismatched input")
            row = dict(data, **{k: v for k, v in fork.items() if k not in settings},
                       exitCode=result.returncode, index=index, ended=time.time())
            validate(row)
            print(json.dumps(row), file=stream, flush=True)
            if (index + 1) % 8 == 0:
                print(f"{index+1}/{len(schedule)} JVMs complete", flush=True)
    if inputs != hashes(build):
        raise ValueError("Classpath changed during measurement")
    (out / "complete.txt").write_text(f"{len(schedule)} verified JVMs\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--session", required=True)
    parser.add_argument("--seed", required=True, type=int)
    parser.add_argument("--blocks", required=True, type=int)
    parser.add_argument("--duration", type=int, default=2000)
    parser.add_argument("--warmup", type=int, default=1500)
    parser.add_argument("--cooldown", type=float, default=.5)
    parser.add_argument("--case", action="append", required=True, help="VU,scenarios,rate,success|mixed")
    args = parser.parse_args()
    if args.blocks < 2 or args.blocks % 2 or args.cooldown < 0:
        parser.error("Use a positive even block count and nonnegative cooldown")
    cases = []
    for item in args.case:
        users, scenarios, rate, workload = item.split(",")
        case = dict(users=int(users), scenarios=int(scenarios), ratePerSecond=int(rate), workload=workload)
        if case in cases:
            parser.error("Duplicate case")
        cases.append(case)
    run(args, list(plan(cases, args.blocks, args.seed, args.session)))


if __name__ == "__main__":
    main()
