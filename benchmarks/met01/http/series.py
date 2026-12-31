#!/usr/bin/env python3
"""Run the matched HTTP observer comparison and verify its raw samples."""
import argparse
import csv
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import statistics
import subprocess
import time

ROOT = Path(__file__).resolve().parent
RUN = None
USERS = 8
WARM_PER_USER = 38
MEASURED = 5000
COOL_SECONDS = 31


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def design():
    result = []
    for group in range(8):
        arms = ("AA", "AB") if group % 4 in (0, 3) else ("AB", "AA")
        positions = "ABBA" if group % 2 == 0 else "BAAB"
        for arm in arms:
            for position in positions:
                enabled = arm == "AB" and position == "B"
                result.append((group + 1, arm, position, enabled))
    return result


def percentile(values, fraction):
    return sorted(values)[math.ceil(len(values) * fraction) - 1]


def geometry(ratios):
    return math.exp(statistics.mean(map(math.log, ratios)))


def percent(ratio):
    return f"{100 * (ratio - 1):+.3f}%"


def require(condition, detail):
    if not condition:
        raise ValueError(detail)


def read_values():
    result = []
    for index, (_, _, _, enabled) in enumerate(design()):
        name = f"{index:02d}-{'after' if enabled else 'before'}"
        with (RUN / (name + ".csv")).open(newline="") as stream:
            rows = [tuple(map(int, row)) for row in csv.reader(stream)]
        with (RUN / (name + ".csv.journal")).open(newline="") as stream:
            journal = [tuple(map(int, row)) for row in csv.reader(stream)]
        expected = WARM_PER_USER + MEASURED // USERS
        require(journal == [(user, expected, expected) for user in range(USERS)], name + " journal")
        require((RUN / (name + ".log")).read_text().count("PASS stock observer") == 1, name + " log")
        require(len(rows) == MEASURED, name + " count")
        require(all(len(r) == 4 and min(r[2:]) > 0 for r in rows), name + " timings")
        require({(r[0], r[1]) for r in rows} == {
            (user, i) for user in range(USERS) for i in range(MEASURED // USERS)
        }, name + " sample IDs")
        result.append(tuple(percentile([r[col] for r in rows], .99) for col in (2, 3)))
    return result


def group_ratios(values, metric):
    groups = []
    for group in range(1, 9):
        def average(arm, position):
            return statistics.mean(values[i][metric] for i, d in enumerate(design())
                                   if d[:3] == (group, arm, position))

        aa = average("AA", "B") / average("AA", "A")
        ab = average("AB", "B") / average("AB", "A")
        groups.append((aa, ab, ab / aa))

    return groups


INTERPRETATION = (
    "Descriptive, order-sensitive estimates only. The stable_adverse flag is a follow-up "
    "heuristic across eight correlated groups. It provides no uncertainty interval, "
    "significance test or causal attribution. The cause remains open."
)


def follow_up_signal(values, legacy=False):
    signals = {}
    for metric, label in enumerate(("success", "cancellation")):
        ratios = [group[2] for group in group_ratios(values, metric)]
        orders = {"ABBA": geometry(ratios[::2]), "BAAB": geometry(ratios[1::2])}
        omissions = [geometry(ratios[:i] + ratios[i + 1:]) for i in range(len(ratios))]
        signals[label] = {
            "adjusted_geometric_ratio": geometry(ratios),
            "order_ratios": orders,
            "leave_one_group_out_ratios": omissions,
            "stable_adverse": all(ratio > 1 for ratio in [*orders.values(), *omissions]),
        }

    result = {"metrics": signals, "run_conditional_pair": any(
        signal["stable_adverse"] for signal in signals.values())}


    if not legacy:
        result["interpretation"] = INTERPRETATION
    return result


def report(values, legacy=False):
    lines = ["# Concurrent HTTP p99", "",
             "Eight VU, one Netty event loop, closed workload. A/A uses the before revision in all "
             "positions. A/B compares before with after. Both use the stock observer. Each JVM contributes its own pooled "
             "5,000-sample p99. Each group normalizes the A/B ratio by the A/A ratio.",
             "Warmup is 38 pairs per VU (304 per JVM). Cancel measures cancel-to-result "
             "after server acknowledgement. Expected transport cancellations are recorded "
             "as successful probe actions. No samples are removed.", ""]
    if not legacy:
        lines.extend([INTERPRETATION, ""])
    for metric, label in enumerate(("Success", "Cancellation")):
        lines.extend([f"## {label}", "", "| Group | Order | A/A | A/B | Adjusted |",
                      "|---|---|---|---|---|"])
        groups = group_ratios(values, metric)
        for group, (aa, ab, adjusted) in enumerate(groups, 1):
            order = "ABBA" if group % 2 else "BAAB"
            lines.append(f"| {group} | {order} | {percent(aa)} | {percent(ab)} | {percent(adjusted)} |")
        lines.append("")
        for label, ratios in zip(("A/A", "A/B", "Adjusted"), zip(*groups)):
            ratios = list(ratios)
            omissions = [geometry(ratios[:i] + ratios[i + 1:]) for i in range(8)]
            lines.append(f"- {label} geometric {percent(geometry(ratios))}, "
                         f"median {percent(statistics.median(ratios))}, "
                         f"positive {sum(r > 1 for r in ratios)}/8, "
                         f"ABBA {percent(geometry(ratios[::2]))}, "
                         f"BAAB {percent(geometry(ratios[1::2]))}, "
                         f"leave-one-group-out {percent(min(omissions))} to {percent(max(omissions))}.")
        for arm in ("AA", "AB"):
            means = [statistics.mean(values[i][metric] for i, d in enumerate(design())
                                     if d[1:3] == (arm, pos)) / 1000 for pos in "AB"]
            lines.append(f"- {arm} mean JVM p99 {means[0]:.3f} to {means[1]:.3f} µs.")
        lines.append("")
    return "\n".join(lines) + "\n"


def verify():
    hashes = json.loads((RUN / "checksums.json").read_text())
    actual = {str(p.relative_to(RUN)) for p in RUN.rglob("*") if p.is_file()}
    require(actual == set(hashes) | {"checksums.json"}, "file inventory")
    for name, expected in hashes.items():
        require(digest(RUN / name) == expected, name)
    meta = json.loads((RUN / "run.json").read_text())
    require(meta["design"] == list(map(list, design())), "fork order")
    require((meta["users"], meta["warmPerUser"], meta["measured"]) ==
            (USERS, WARM_PER_USER, MEASURED), "workload")
    require(meta["sourceSha256"] == digest(ROOT / "HttpProbe.java"), "probe source")
    values = read_values()
    saved = json.loads((RUN / "signal.json").read_text())
    legacy = "interpretation" not in saved
    require(saved == follow_up_signal(values, legacy), "signal.json")
    require((RUN / "report.md").read_text() == report(values, legacy), "report.md")
    print(INTERPRETATION)
    print(f"Verified {len(design())} JVMs")


def classpath(revision):
    return os.pathsep.join((revision / "classpaths.txt").read_text().strip().splitlines())


def classpath_hashes(cp):
    hashes = {}
    for entry in dict.fromkeys(cp.split(os.pathsep)):
        path = Path(entry)
        if path.is_file():
            hashes[entry] = digest(path)
        elif path.is_dir():
            for child in sorted(path.rglob("*")):
                if child.is_file():
                    hashes[str(child)] = digest(child)
    return hashes


def run(before, after):
    RUN.mkdir(parents=True, exist_ok=False)
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java")
    javac = str(Path(java).with_name("javac"))
    revisions = {"before": before, "after": after}
    cps = {side: classpath(path) for side, path in revisions.items()}
    for side, cp in cps.items():
        classes = RUN / ("classes-" + side)
        classes.mkdir()
        cmd = [javac, "-cp", cp, "-d", str(classes), str(ROOT / "HttpProbe.java")]
        with (RUN / (side + "-javac.log")).open("w") as log:
            subprocess.run(cmd, stdout=log, stderr=subprocess.STDOUT, check=True)
    metadata = dict(design=design(), users=USERS, warmPerUser=WARM_PER_USER,
                    measured=MEASURED, coolingSeconds=COOL_SECONDS, classpaths=cps,
                    revisions={side: {"commit": (path / "revision.txt").read_text().strip(),
                                      "tree": (path / "tree.txt").read_text().strip()}
                               for side, path in revisions.items()},
                    java=subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True),
                    platform=platform.platform(), load=os.getloadavg(), started=time.time(),
                    sourceSha256=digest(ROOT / "HttpProbe.java"),
                    classpathHashes={side: classpath_hashes(cp) for side, cp in cps.items()})
    (RUN / "run.json").write_text(json.dumps(metadata, indent=2) + "\n")
    for index, (_, _, _, use_after) in enumerate(design()):
        if index:
            time.sleep(COOL_SECONDS)
        side = "after" if use_after else "before"
        name = f"{index:02d}-{side}"
        cp = os.pathsep.join([str(RUN / ("classes-" + side)), cps[side]])
        cmd = [java, "-Xms1g", "-Xmx1g", "-XX:+UseG1GC",
               f"-Xlog:gc:file={RUN / (name + '.gc')}", "-cp", cp,
               "io.blaster.benchmark.http.HttpProbe", str(USERS),
               str(WARM_PER_USER), str(MEASURED), str(RUN / (name + ".csv"))]
        (RUN / (name + ".command.json")).write_text(json.dumps(cmd, indent=2) + "\n")
        with (RUN / (name + ".log")).open("w") as log:
            subprocess.run(cmd, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=180)
        print(name, flush=True)
    values = read_values()
    (RUN / "report.md").write_text(report(values))
    (RUN / "signal.json").write_text(json.dumps(follow_up_signal(values), indent=2) + "\n")
    hashes = {str(p.relative_to(RUN)): digest(p) for p in RUN.rglob("*") if p.is_file()}
    (RUN / "checksums.json").write_text(json.dumps(hashes, indent=2, sort_keys=True) + "\n")
    verify()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--before", type=Path)
    parser.add_argument("--after", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--verify", action="store_true")
    args = parser.parse_args()
    RUN = args.output.resolve()
    if args.verify:
        verify()
    elif args.before and args.after:
        run(args.before.resolve(), args.after.resolve())
    else:
        parser.error("--before and --after are required for a run")
