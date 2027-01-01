"""Check the published MET-02 tables against the committed measurements."""

import csv
import statistics
from pathlib import Path

import analyze

REVIEW = Path(__file__).resolve().parent / "review"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def table(document, section, index=0):
    """Return the data rows of a Markdown table in the named section."""
    marker = "## " + section + "\n"
    require(document.count(marker) == 1, f"Missing or duplicate section: {section}")
    body = document.split(marker, 1)[1].split("\n## ", 1)[0]
    tables = []
    current = []
    for line in body.splitlines() + [""]:
        if line.startswith("|"):
            current.append([cell.strip() for cell in line.strip("|").split("|")])
        elif current:
            tables.append(current)
            current = []
    require(len(tables) > index, f"Missing table in {section}")
    rows = tables[index]
    require(len(rows) >= 3 and all(set(cell) <= set("-: ") for cell in rows[1]),
            f"Invalid table in {section}")
    return rows[2:]


def compare(document, section, expected, index=0):
    actual = table(document, section, index)
    require(len(actual) == len(expected),
            f"{section}: expected {len(expected)} rows, got {len(actual)}")
    for number, (got, wanted) in enumerate(zip(actual, expected), 1):
        require(got == wanted, f"{section}, row {number}: expected {wanted}, got {got}")


def number(value, decimals=0):
    return f"{value:,.{decimals}f}".replace("-", "−")


def signed(value, decimals=2):
    return f"{value:+.{decimals}f}".replace("-", "−")


def percent(value):
    return signed(value * 100) + "%"


def interval(bounds, scale, decimals, suffix=""):
    return f"{signed(bounds[0] * scale, decimals)} to {signed(bounds[1] * scale, decimals)}{suffix}"


def read_analysis(name):
    with (REVIEW / (name + ".jsonl")).open() as stream:
        return analyze.load(stream)


def effect(blocks, orders, predicate, metric):
    relative = analyze.METRICS[metric][1]
    values = []
    for key in sorted(blocks):
        if predicate(key, orders[key]):
            slots = blocks[key]
            order = orders[key]
            values.append(analyze.arm_effect(slots, "AB", order, metric, relative)
                          - analyze.arm_effect(slots, "AA", order, metric, relative))
    require(values, "Empty slice")
    return analyze.convert(statistics.mean(values), relative)


def primary_tables(document):
    blocks, orders = read_analysis("primary")
    report = analyze.analyze(blocks, orders)
    require(len(report["cases"]) == 1, "Expected one primary case")
    metrics = report["cases"][0]["metrics"]
    rows = []
    for label, key, decimals, scale, relative, suffix in (
        ("Actions/s", "throughput", 0, 100, True, "%"),
        ("CPU ns/action", "cpuPerAction", 1, 100, True, "%"),
        ("B/action", "allocationPerAction", 2, 1, False, ""),
        ("Admission p99, µs", "admissionP99", 1, .001, False, ""),
        ("Snapshot construction, µs", "freeze", 1, .001, False, ""),
    ):
        metric = metrics[key]
        level_scale = .001 if key in ("admissionP99", "freeze") else 1
        def change(value):
            if relative:
                return signed(value * scale) + "%"
            return signed(value * scale, decimals)
        rows.append([label, number(metric["stock"] * level_scale, decimals),
                     number(metric["candidate"] * level_scale, decimals),
                     change(metric["aaDrift"]), change(metric["abChange"]),
                     change(metric["adjustedChange"]),
                     interval(metric["ci95"], scale, 2 if relative else decimals, suffix)])
    compare(document, "Paired Runner comparison", rows)
    slices = []
    sessions = sorted(report["cases"][0]["sessions"])
    require(len(sessions) == 2, "Expected two primary sessions")
    selections = [(f"Session {i}", lambda key, order, s=s: key[1] == s)
                  for i, s in enumerate(sessions, 1)]
    selections += [(f"{order}, both sessions", lambda key, actual, o=order: actual == o)
                   for order in ("ABBA", "BAAB")]
    for label, predicate in selections:
        slices.append([label, *(percent(effect(blocks, orders, predicate, metric))
                                for metric in ("throughput", "cpuPerAction"))])
    compare(document, "Paired Runner comparison", slices, 1)


def secondary_table(document):
    blocks, orders = read_analysis("secondary")
    report = analyze.analyze(blocks, orders)
    cases = {(c["case"]["users"], c["case"]["scenarios"], c["case"]["ratePerSecond"],
              c["case"]["workload"]): c["metrics"] for c in report["cases"]}
    selections = [(64, 1, 0, "success"), (256, 1, 0, "success"),
                  (256, 4, 0, "success"), (64, 1, 50000, "success"),
                  (64, 4, 50000, "success"), (256, 1, 50000, "success"),
                  (256, 4, 50000, "success"), (64, 4, 0, "mixed")]
    require(set(cases) == set(selections), "Unexpected secondary cases")
    rows = []
    for case in selections:
        users, scenarios, rate, workload = case
        metrics = cases[case]
        throughput = metrics["throughput"]["adjustedChange"]
        display = "<0.01% magnitude" if abs(throughput) < .0001 else percent(throughput)
        label = "50k/s" if rate else "Unpaced"
        if workload == "mixed":
            label += " mixed outcomes"
        rows.append([str(users), str(scenarios), label, display,
                     percent(metrics["cpuPerAction"]["adjustedChange"])])
    compare(document, "Secondary cases", rows)


def read_csv(name):
    with (REVIEW / name).open(newline="") as stream:
        return list(csv.DictReader(stream))


def span(values, decimals):
    low, high = min(values), max(values)
    if low == high:
        return number(low, decimals)
    return number(low, decimals) + "–" + number(high, decimals)


def memory_tables(document):
    records = read_csv("memory.csv")
    require(len(records) == 8, "Expected eight memory records")
    groups = {arm: [r for r in records if r["variant"] == arm]
              for arm in ("stock", "candidate")}
    for arm, rows in groups.items():
        require(len(rows) == 4 and len({(r["distribution"], r["repeat"]) for r in rows}) == 4,
                f"Incomplete memory records: {arm}")
        require(all(r["status"] == "SUCCESS" and r["keys"] == "256"
                    and r["scenarios"] == "4" and r["actions"] == "500000" for r in rows),
                f"Unexpected memory settings: {arm}")
    def memory_values(rows):
        return [
            number(int(rows[0]["first_bytes"])) if len({r["first_bytes"] for r in rows}) == 1 else "",
            span([(int(r["filled_heap"]) - int(r["baseline_heap"])) / 2**20 for r in rows], 2),
            span([float(r["on_bytes_per_action"]) - float(r["off_bytes_per_action"]) for r in rows], 2),
            number(int(rows[0]["freeze_allocated_bytes"]))
            if len({r["freeze_allocated_bytes"] for r in rows}) == 1 else "",
            span([int(r["sampled_freeze_heap_growth"]) / 2**20 for r in rows], 1),
            span([int(r["freeze_ns"]) / 1e6 for r in rows], 1),
        ]
    stock, candidate = (memory_values(groups[arm]) for arm in ("stock", "candidate"))
    labels = ["First fill allocation, bytes", "Retained after fill, MiB above baseline",
              "Warm recording, B/action", "Freeze allocation, bytes",
              "Sampled heap growth during freeze, MiB", "Freeze time, ms"]
    compare(document, "Memory and publication", [list(row) for row in zip(labels, stock, candidate)])
    stops = read_csv("stop.csv")
    require(len(stops) == 8, "Expected eight stop records")
    rows = []
    for label, late, field in (
        ("Immediate publication", "false", "publicationNs"),
        ("Immediate cleanup", "false", "cleanupNs"),
        ("Partial publication", "true", "publicationNs"),
        ("Late cleanup", "true", "cleanupNs"),
    ):
        values = []
        for arm in ("stock", "candidate"):
            subset = [r for r in stops if r["variant"] == arm and r["late"] == late]
            require(len(subset) == 2 and len({r["repeat"] for r in subset}) == 2,
                    f"Incomplete stop records: {arm}, {late}")
            values.append(span([int(r[field]) / 1e6 for r in subset], 1))
        rows.append([label, *values])
    compare(document, "Memory and publication", rows, 1)


def check():
    """Raise ValueError if any published table differs from the evidence."""
    document = (REVIEW / "README.md").read_text()
    primary_tables(document)
    secondary_table(document)
    memory_tables(document)


if __name__ == "__main__":
    check()
    print("Published MET-02 tables match the committed evidence.")
