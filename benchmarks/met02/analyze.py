"""Analyze matched MET-02 blocks from JSONL. See --help for the input contract."""

import argparse
import json
import math
import random
import statistics
import sys
from collections import defaultdict
from pathlib import Path


CASE_FIELDS = ("users", "scenarios", "ratePerSecond", "workload", "keys")
INTEGER_FIELDS = (
    "actions", "successes", "errors", "cancelled", "elapsedNs", "processCpuNs",
    "allocatedBytes", "admissionP99Ns", "freezeNs", "gcCount", "gcTimeMs",
)
METRICS = {
    "throughput": ("actions/s", True),
    "cpuPerAction": ("ns/action", True),
    "allocationPerAction": ("B/action", False),
    "admissionP99": ("ns", False),
    "freeze": ("ns", False),
    "gcCount": ("collections", False),
    "gcTime": ("ms", False),
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def integer(value, name, minimum=0):
    require(type(value) is int and value >= minimum, f"{name} must be an integer >= {minimum}")
    return value


def validate(row):
    require(isinstance(row, dict), "expected an object")
    for field in ("session", "workload"):
        require(isinstance(row.get(field), str) and row[field].strip(), f"invalid {field}")
    require(row.get("mode") in ("A", "B", "C"), "invalid mode")
    integer(row.get("durationMs"), "durationMs", 1)
    integer(row.get("warmupMs"), "warmupMs")
    for field in ("users", "scenarios", "keys"):
        integer(row.get(field), field, 1)
    integer(row.get("ratePerSecond"), "ratePerSecond")
    require(row["scenarios"] <= row["users"], "scenarios exceeds users")
    require(row["workload"] in ("success", "mixed"), "invalid workload")
    integer(row.get("block"), "block")
    require(row.get("arm") in ("AA", "AB"), "invalid arm")
    require(row.get("order") in ("ABBA", "BAAB"), "invalid order")
    position = integer(row.get("position"), "position")
    require(position < 4, "position out of range")
    expected = "stock" if row["arm"] == "AA" or row["order"][position] == "A" else "candidate"
    require(row.get("variant") == expected, f"variant must be {expected} at position {position}")
    for field in INTEGER_FIELDS:
        integer(row.get(field), field, 1 if field in ("actions", "elapsedNs", "processCpuNs") else 0)
    require(row["actions"] == row["successes"] + row["errors"] + row["cancelled"],
            "action outcomes do not sum to actions")
    require(row["cancelled"] == 0, "cancelled actions invalidate a measurement")
    if row["workload"] == "success":
        require(row["errors"] == 0, "unexpected errors in success workload")
    if "exitCode" in row:
        require(type(row["exitCode"]) is int and row["exitCode"] == 0, "invalid exitCode")
    return {
        "throughput": row["actions"] * 1e9 / row["elapsedNs"],
        "cpuPerAction": row["processCpuNs"] / row["actions"],
        "allocationPerAction": row["allocatedBytes"] / row["actions"],
        "admissionP99": row["admissionP99Ns"],
        "freeze": row["freezeNs"],
        "gcCount": row["gcCount"],
        "gcTime": row["gcTimeMs"],
    }


def load(lines):
    blocks = defaultdict(dict)
    orders = {}
    settings = {}
    for number, line in enumerate(lines, 1):
        try:
            row = json.loads(line)
            values = validate(row)
            case = tuple(row[field] for field in CASE_FIELDS)
            config = (row["mode"], row["durationMs"], row["warmupMs"])
            require(settings.setdefault(case, config) == config, "unequal settings within case")
            key = (case, row["session"], row["block"])
            order = row["order"]
            require(orders.setdefault(key, order) == order, "inconsistent order within matched block")
            slot = (row["arm"], row["position"])
            require(slot not in blocks[key], f"duplicate slot {slot}")
            blocks[key][slot] = values
        except (ValueError, KeyError, TypeError, OverflowError) as exc:
            raise ValueError(f"line {number}: {exc}") from exc
    require(bool(blocks), "empty input")
    for key, slots in blocks.items():
        require(len(slots) == 8, f"incomplete matched block {key}")
    return blocks, orders


def arm_effect(slots, arm, order, metric, relative):
    a = [slots[(arm, i)][metric] for i, label in enumerate(order) if label == "A"]
    b = [slots[(arm, i)][metric] for i, label in enumerate(order) if label == "B"]
    if relative:
        return statistics.mean(map(math.log, b)) - statistics.mean(map(math.log, a))
    return statistics.mean(b) - statistics.mean(a)


def percentile(values, p):
    index = (len(values) - 1) * p
    lo = math.floor(index)
    return values[lo] + (values[min(lo + 1, len(values) - 1)] - values[lo]) * (index - lo)


def convert(value, relative):
    return math.expm1(value) if relative else value


def summarize_metric(rows, metric, relative, resamples, rng, minimum_effect):
    # Each row contains an entire matched block. Keep its A/A control paired
    # with its A/B observation throughout resampling.
    groups = defaultdict(list)
    for order, slots in rows:
        aa = arm_effect(slots, "AA", order, metric, relative)
        ab = arm_effect(slots, "AB", order, metric, relative)
        levels = []
        for arm in ("AA", "AB"):
            for label in ("A", "B"):
                values = [slots[(arm, i)][metric] for i, item in enumerate(order) if item == label]
                levels.append(statistics.mean(map(math.log, values)) if relative else statistics.mean(values))
        groups[order].append((aa, ab, ab - aa, *levels))
    all_rows = [entry for group in groups.values() for entry in group]

    def summary(entries):
        def level(index):
            value = statistics.mean(x[index] for x in entries)
            return math.exp(value) if relative else value

        return {
            "aaA": level(3), "aaB": level(4),
            "stock": level(5), "candidate": level(6),
            "aaDrift": convert(statistics.mean(x[0] for x in entries), relative),
            "abChange": convert(statistics.mean(x[1] for x in entries), relative),
            "adjustedChange": convert(statistics.mean(x[2] for x in entries), relative),
            "blocks": len(entries),
        }

    result = summary(all_rows)
    result["byOrder"] = {order: summary(entries) for order, entries in sorted(groups.items())}
    result["ci95"] = None
    if len(groups) == 2 and all(len(group) >= 2 for group in groups.values()):
        estimates = []
        for _ in range(resamples):
            total = sum(rng.choice(group)[2] for group in groups.values() for _ in group)
            estimates.append(convert(total / len(all_rows), relative))
        estimates.sort()
        result["ci95"] = [percentile(estimates, .025), percentile(estimates, .975)]
    result["orderReversal"] = len(groups) == 2 and (
        result["byOrder"]["ABBA"]["adjustedChange"] * result["byOrder"]["BAAB"]["adjustedChange"] < 0
    )
    if relative:
        sd = statistics.stdev(x[2] for x in all_rows) if len(all_rows) > 1 else None
        sizing = None
        if sd is not None and minimum_effect is not None:
            # Normal approximation for two-sided 5% significance and 80% power.
            n = math.ceil(((1.959964 + .841621) * sd / math.log1p(minimum_effect)) ** 2)
            sizing = max(4, n + n % 2)
        result["pilotLogSd"] = sd
        result["suggestedBalancedBlocks"] = sizing
    return result


def analyze(blocks, orders, resamples=10000, seed=1, minimum_effect=None):
    rng = random.Random(seed)
    cases = defaultdict(list)
    for key in sorted(blocks):
        case, session, _ = key
        cases[case].append((session, orders[key], blocks[key]))
    output = []
    for case, rows in sorted(cases.items()):
        metrics = {}
        for name, (unit, relative) in METRICS.items():
            metrics[name] = {
                "unit": unit,
                "changeUnit": "fraction" if relative else unit,
                **summarize_metric([(order, slots) for _, order, slots in rows], name, relative,
                                   resamples, rng, minimum_effect),
            }
        sessions = defaultdict(int)
        for session, _, _ in rows:
            sessions[session] += 1
        output.append({
            "case": dict(zip(CASE_FIELDS, case)),
            "sessions": dict(sorted(sessions.items())),
            "precision": "estimated" if metrics["throughput"]["ci95"] is not None else "insufficient",
            "metrics": metrics,
        })
    return {
        "method": "Matched block A/B minus A/A; log ratios for throughput and CPU, differences for other metrics",
        "interval": "95% percentile bootstrap of matched blocks stratified by order",
        "resamples": resamples, "seed": seed, "minimumEffect": minimum_effect,
        "sizing": "Exploratory normal approximation, two-sided alpha 0.05, power 0.80; balanced total blocks",
        "cases": output,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__, epilog=(
        "Input is one flat MetricsDiagnostic JSON object per line, plus session (string), block "
        "(integer), arm (AA or AB), order (ABBA or BAAB), position (0..3), and variant "
        "(stock or candidate). Each case/session/block requires both arms with four positions. "
        "AA uses stock in every position. Output is JSON on stdout."
    ))
    parser.add_argument("input", type=Path)
    parser.add_argument("--resamples", type=int, default=10000)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument("--minimum-effect", type=float, help="Minimum useful relative effect, e.g. 0.05")
    args = parser.parse_args()
    if args.resamples < 100:
        parser.error("--resamples must be at least 100")
    if args.minimum_effect is not None and not 0 < args.minimum_effect < 1:
        parser.error("--minimum-effect must be between 0 and 1")
    try:
        with args.input.open() as stream:
            blocks, orders = load(stream)
        report = analyze(blocks, orders, args.resamples, args.seed, args.minimum_effect)
        print(json.dumps(report, indent=2, allow_nan=False))
    except (OSError, ValueError, OverflowError) as exc:
        print(f"Analysis failed: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
