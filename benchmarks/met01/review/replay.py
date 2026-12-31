"""Recompute the four estimates from sanitized JVM summaries, without the driver."""
import csv
from pathlib import Path
from statistics import geometric_mean, mean

ROOT = Path(__file__).resolve().parent


def read(name):
    with (ROOT / name).open(newline="") as stream:
        rows = list(csv.DictReader(stream))
    if len(rows) != 64:
        raise ValueError(name)
    for i, row in enumerate(rows):
        group = i // 8
        arms = ("AA", "AB") if group % 4 in (0, 3) else ("AB", "AA")
        arm = arms[i // 4 % 2]
        position = ("ABBA" if group % 2 == 0 else "BAAB")[i % 4]
        revision = "after" if arm == "AB" and position == "B" else "before"
        if (row["group"], row["arm"], row["position"], row["revision"], row["fork"]) != (
                str(group + 1), arm, position, revision, f"{i:02d}-{revision}"):
            raise ValueError(f"{name} fork {i}")
    return rows


def ratio(block, metric):
    def average(position):
        return mean(int(r[metric]) for r in block if r["position"] == position)
    return average("B") / average("A")


def summarize(rows, metric):
    def arm_ratios(arm):
        return [ratio([r for r in rows[i:i + 8] if r["arm"] == arm], metric)
                for i in range(0, 64, 8)]
    aa, ab = arm_ratios("AA"), arm_ratios("AB")
    adjusted = [b / a for a, b in zip(aa, ab)]
    omitted = [geometric_mean(adjusted[:i] + adjusted[i + 1:]) for i in range(8)]
    return [geometric_mean(values) for values in (aa, ab, adjusted, adjusted[::2],
                                                  adjusted[1::2])] + [min(omitted), max(omitted)]


def replay_runner():
    with (ROOT / "runner.csv").open() as stream:
        forks = list(csv.DictReader(stream))
    if len(forks) != 115 or sum(r["pilot"] == "True" for r in forks) != 5:
        raise ValueError("Runner inventory")
    for users in (1, 8, 64, 256, 1024):
        rates = {(r["repeat"], r["mode"]): int(r["actions"]) * 1e9 / int(r["elapsedNs"])
                 for r in forks if int(r["users"]) == users and r["rate"] == "0"
                 and r["profiled"] == r["pilot"] == "False"}
        losses = [100 * (1 - rates[i, "C"] / rates[i, "B"]) for i in ("0", "1")]
        print(f"Runner {users} VU, paired throughput loss {losses[0]:.2f}%, {losses[1]:.2f}%")
    with (ROOT / "historical.csv").open() as stream:
        for r in csv.DictReader(stream):
            loss = 100 * (1 - float(r["on_per_s"]) / float(r["off_per_s"]))
            print(f"Historical {r['vu']} VU pair {r['pair']}, loss {loss:.2f}%")


if __name__ == "__main__":
    print("Series, metric, A/A, A/B, adjusted, ABBA, BAAB, omission min, omission max")
    for series in ("v9.csv", "psp.csv"):
        for column in ("success_p99_ns", "cancel_p99_ns"):
            results = summarize(read(series), column)
            print(series, column, *(f"{100 * (r - 1):+.3f}%" for r in results), sep=", ")
    replay_runner()
