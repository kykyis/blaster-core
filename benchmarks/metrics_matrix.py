"""Run independent MET-01 JVM forks and retain local raw evidence (Python 3.9+)."""

import argparse
import ctypes
import hashlib
import itertools
import json
import os
import platform
import resource
import subprocess
import sys
import time
from pathlib import Path

from metrics_jfr import analyze

ROOT = Path(__file__).resolve().parents[1]
MAIN = "io.blaster.core.run.MetricsDiagnostic"


def write_json(path, data):
    path.write_text(json.dumps(data, indent=2, sort_keys=True) + "\n")


def command_output(command):
    return subprocess.check_output(command, cwd=ROOT, text=True, stderr=subprocess.STDOUT).strip()


class HostSampler:
    """Read host ticks and child process RSS/CPU without spawning a sampling command."""

    def __init__(self):
        self.system = platform.system()
        self.page_size = os.sysconf("SC_PAGE_SIZE")
        self.ticks = os.sysconf("SC_CLK_TCK")
        self.lib = None
        if self.system == "Darwin":
            self.lib = ctypes.CDLL("/usr/lib/libSystem.B.dylib", use_errno=True)
            self.proc = ctypes.CDLL("/usr/lib/libproc.dylib", use_errno=True)
            self.host = self.lib.mach_host_self()

    def host_ticks(self):
        if self.system == "Darwin":
            values = (ctypes.c_uint32 * 4)()
            count = ctypes.c_uint32(4)
            if self.lib.host_statistics(self.host, 3, ctypes.byref(values), ctypes.byref(count)):
                raise OSError("host_statistics failed")
            user, system, idle, nice = values
            return user + system + nice, idle
        if self.system == "Linux":
            with open("/proc/stat") as stream:
                values = list(map(int, stream.readline().split()[1:]))
            return sum(values[:3]) + sum(values[5:8]), values[3] + values[4]
        raise OSError("Host CPU sampling unavailable")

    def process(self, pid):
        if self.system == "Darwin":
            data = ctypes.create_string_buffer(96)
            if self.proc.proc_pidinfo(pid, 4, 0, data, 96) != 96:
                raise OSError("proc_pidinfo failed")
            values = (ctypes.c_uint64 * 12).from_buffer(data)
            return {"rssBytes": values[1], "cpuNs": values[2] + values[3]}
        if self.system == "Linux":
            text = Path(f"/proc/{pid}/stat").read_text()
            fields = text[text.rfind(")") + 2:].split()
            cpu = (int(fields[11]) + int(fields[12])) * 1_000_000_000 // self.ticks
            return {"rssBytes": int(fields[21]) * self.page_size, "cpuNs": cpu}
        raise OSError("Process sampling unavailable")

    def memory(self):
        if self.system == "Darwin":
            size = ctypes.c_uint64()
            length = ctypes.c_size_t(8)
            if self.lib.sysctlbyname(b"hw.memsize", ctypes.byref(size), ctypes.byref(length), None, 0):
                return None
            return size.value
        if self.system == "Linux":
            for line in Path("/proc/meminfo").read_text().splitlines():
                if line.startswith("MemTotal:"):
                    return int(line.split()[1]) * 1024
        return None


def run_fork(command, stem, sampler, timeout):
    samples_path = stem.with_suffix(".samples.jsonl")
    stdout_path = stem.with_suffix(".stdout.json")
    stderr_path = stem.with_suffix(".stderr.log")
    start = time.monotonic_ns()
    wall_start = time.time_ns()
    max_rss = 0
    prev_ticks = None
    samples = 0
    errors = 0
    with stdout_path.open("w") as out, stderr_path.open("w") as err, samples_path.open("w") as raw:
        proc = subprocess.Popen(command, cwd=ROOT, stdout=out, stderr=err)
        while True:
            child, status, usage = os.wait4(proc.pid, os.WNOHANG)
            if child:
                proc.returncode = os.waitstatus_to_exitcode(status)
                break
            now = time.time_ns()
            sample = {"epochNs": now, "monotonicNs": time.monotonic_ns()}
            try:
                sample.update(sampler.process(proc.pid))
                busy, idle = sampler.host_ticks()
                if prev_ticks is not None:
                    db, di = busy - prev_ticks[0], idle - prev_ticks[1]
                    if db + di > 0 and db >= 0 and di >= 0:
                        sample["hostBusyFraction"] = db / (db + di)
                prev_ticks = (busy, idle)
                max_rss = max(max_rss, sample["rssBytes"])
            except (OSError, ValueError, IndexError) as exc:
                sample["sampleError"] = str(exc)
                errors += 1
            raw.write(json.dumps(sample) + "\n")
            samples += 1
            if (time.monotonic_ns() - start) / 1e9 > timeout:
                proc.kill()
                _, status, usage = os.wait4(proc.pid, 0)
                proc.returncode = os.waitstatus_to_exitcode(status)
                break
            time.sleep(0.1)
    rss_multiplier = 1 if platform.system() == "Darwin" else 1024
    meta = {
        "command": command, "startEpochNs": wall_start, "endEpochNs": time.time_ns(),
        "wallNs": time.monotonic_ns() - start, "exitCode": proc.returncode,
        "maxRssBytes": max(max_rss, usage.ru_maxrss * rss_multiplier),
        "sampleCount": samples, "sampleErrors": errors,
        "userCpuSeconds": usage.ru_utime, "systemCpuSeconds": usage.ru_stime,
    }
    write_json(stem.with_suffix(".process.json"), meta)
    if proc.returncode != 0:
        raise RuntimeError(f"JVM failed ({proc.returncode}); inspect {stderr_path}")
    try:
        result = json.loads(stdout_path.read_text())
    except (ValueError, OSError) as exc:
        raise RuntimeError(f"Invalid runner output in {stdout_path}") from exc
    if result["actions"] != result["successes"] + result["errors"] + result["cancelled"]:
        raise RuntimeError(f"Outcome count mismatch in {stdout_path}")
    return result, meta


def phase_boundaries(result):
    mapping = {
        "execution": ("executionStartEpochMs", "executionEndEpochMs"),
        "freeze": ("freezeStartEpochMs", "freezeEndEpochMs"),
        "report": ("reportStartEpochMs", "reportEndEpochMs"),
    }
    boundaries = {
        name: [int(result[start]) * 1_000_000, int(result[end]) * 1_000_000]
        for name, (start, end) in mapping.items()
        if start in result and end in result and 0 < result[start] <= result[end]
    }
    # Freeze duration is monotonic nanoseconds, while its end timestamp is
    # rounded down to milliseconds. Use the midpoint of that millisecond.
    if "freeze" in boundaries and result.get("freezeNs", 0) > 0:
        end = boundaries["freeze"][1] + 500_000
        boundaries["freeze"] = [end - int(result["freezeNs"]), end]
    return boundaries


def java_tool(name):
    home = os.environ.get("JAVA_HOME")
    return str(Path(home) / "bin" / name) if home else name


def create_jfc(directory):
    config = directory / "metrics-profile.jfc"
    command = [
        java_tool("jfr"), "configure", "--input", "profile.jfc", "--output", str(config),
        "jdk.JavaMonitorEnter#enabled=true", "jdk.JavaMonitorEnter#stackTrace=true",
        "jdk.JavaMonitorEnter#threshold=1ms", "allocation-profiling=high",
    ]
    with (directory / "jfr-config.log").open("w") as log:
        subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, check=True)
    return config


def classpath_from_gradle(directory):
    command = ["./gradlew", "-q", ":blaster-core:metricsDiagnosticClasses",
               ":blaster-core:metricsDiagnosticClasspath"]
    log = directory / "classpath-build.log"
    with log.open("w") as stream:
        subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT, check=True)
    for line in log.read_text().splitlines():
        if line.startswith("METRICS_CLASSPATH="):
            return line.split("=", 1)[1]
    raise RuntimeError(f"Classpath marker missing in {log}")


def environment(sampler):
    return {
        "gitHead": command_output(["git", "rev-parse", "HEAD"]),
        "gitStatus": command_output(["git", "status", "--short"]),
        "harnessSha256": {
            str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in sorted([ROOT / "benchmarks/metrics_matrix.py", ROOT / "benchmarks/metrics_jfr.py",
                                *(ROOT / "blaster-core/src/metricsDiagnostic").rglob("*")])
            if path.is_file()
        },
        "gitDiffSha256": hashlib.sha256(subprocess.check_output(
            ["git", "diff", "--binary", "HEAD"], cwd=ROOT)).hexdigest(),
        "platform": platform.platform(), "architecture": platform.machine(),
        "logicalCpus": os.cpu_count(), "physicalMemoryBytes": sampler.memory(),
        "loadAverageAtStart": os.getloadavg(), "javaVersion": command_output([java_tool("java"), "-version"]),
        "pythonVersion": platform.python_version(),
    }


def run_case(args, directory, sampler, classpath, config, name, mode, users, rate,
             keys, scenarios, workload, profiled, duration=None, warmup=None):
    stem = directory / name
    command = [java_tool("java"), "-Xms" + args.heap, "-Xmx" + args.heap, "-XX:+UseG1GC"]
    if profiled:
        recording = stem.with_suffix(".jfr")
        if "," in str(recording) or "," in str(config):
            raise ValueError("JFR paths cannot contain commas")
        command.append("-Xlog:jfr+startup=off")
        command.append(f"-XX:StartFlightRecording=filename={recording},settings={config},dumponexit=true")
    command += ["-cp", classpath, MAIN, mode, str(users), str(duration or args.duration_ms),
                str(keys), str(scenarios), workload, str(rate), str(warmup if warmup is not None else args.warmup_ms)]
    print(f"Running {name}", flush=True)
    result, meta = run_fork(command, stem, sampler, args.timeout)
    row = {"name": name, "mode": mode, "users": users, "rate": rate, "keys": keys,
           "scenarios": scenarios, "workload": workload, "profiled": profiled,
           "result": result, "process": meta}
    if profiled:
        jfr_summary = analyze(recording, stem.with_suffix(".jfr-summary.json"), phase_boundaries(result), java_tool("jfr"))
        execution = [group for group in jfr_summary["groups"] if group["timePhase"] == "execution"]
        monitors = [group for group in execution if group["event"] == "jdk.JavaMonitorEnter"]
        row["jfrExecution"] = {
            "runControlMonitorEvents": sum(group.get("runControlMonitorEvents", 0) for group in monitors),
            "runControlWaitNs": sum(group.get("runControlWaitNs", 0) for group in monitors),
            "monitorByStackPhase": [
                {"phase": group["stackPhase"], "events": group.get("runControlMonitorEvents", 0),
                 "waitNs": group.get("runControlWaitNs", 0), "waitP99Ns": group.get("waitP99Ns")}
                for group in monitors if group.get("runControlMonitorEvents", 0)
            ],
            "executionSamples": sum(group["events"] for group in execution
                                    if group["event"] == "jdk.ExecutionSample"),
            "allocationSampleWeightBytes": sum(group.get("sampleWeightBytes", 0) for group in execution),
        }
    return row


def parse_list(value):
    numbers = [int(item) for item in value.split(",")]
    if not numbers or min(numbers) < 1:
        raise argparse.ArgumentTypeError("Expected comma-separated positive integers")
    return list(dict.fromkeys(numbers))


def case_matrix(users, rates, keys, scenarios, sweep_users, mixed):
    cases = {(user, rate, 1, 1, "success") for user in users for rate in [0, rates[0]]}
    cases.update((sweep_users, rate, 1, 1, "success") for rate in rates)
    # Cardinality and outcome mix are independent of the VU sweep.
    for key_count, scenario_count in itertools.product(keys, scenarios):
        cases.add((max(users), 0, key_count, scenario_count, "success"))
        if mixed:
            cases.add((max(users), 0, key_count, scenario_count, "mixed"))
    return sorted(cases)


def median(values):
    import statistics
    return statistics.median(values) if values else None


def report(rows, directory):
    groups = {}
    for row in rows:
        if row.get("pilot"):
            continue
        key = (row["users"], row["rate"], row["keys"], row["scenarios"], row["workload"])
        groups.setdefault(key, {}).setdefault((row["mode"], row["profiled"]), []).append(row)
    summary = []
    lines = [
        "# MET-01 local measurement", "",
        "Each row summarizes independent JVM forks. Throughput is completed Actions/s. "
        "Ranges show independent fork variation. JFR allocation weights and CPU samples are estimates.", "",
        "| VU | Target/s | Keys | Scenarios | Workload | Mode | JFR | Actions/s median [min, max] | "
        "B/Action | CPU s | Max RSS MiB | Admission p99 ns | Freeze ms |",
        "|---:|---:|---:|---:|---|---|---|---:|---:|---:|---:|---:|---:|",
    ]
    for key, modes in sorted(groups.items()):
        for (mode, profiled), forks in sorted(modes.items()):
            results = [fork["result"] for fork in forks]
            rates = [r["actions"] * 1e9 / r["elapsedNs"] for r in results]
            allocations = [r["allocatedBytes"] / r["actions"] for r in results if r["actions"]]
            cpu = [r["processCpuNs"] / 1e9 for r in results]
            rss = [fork["process"]["maxRssBytes"] / 1048576 for fork in forks]
            admissions = [r["admissionP99Ns"] for r in results]
            freezes = [r["freezeNs"] / 1e6 for r in results]
            item = {"users": key[0], "rate": key[1], "keys": key[2], "scenarios": key[3],
                    "workload": key[4], "mode": mode, "profiled": profiled,
                    "forks": len(forks), "throughputMedian": median(rates),
                    "throughputMin": min(rates), "throughputMax": max(rates),
                    "allocatedBytesPerActionMedian": median(allocations),
                    "allocatedBytesPerSecondMedian": median([r["allocatedBytes"] * 1e9 / r["elapsedNs"] for r in results]),
                    "actionP99NsMedian": median([r["actionP99Ns"] for r in results]),
                    "admissionP999NsMedian": median([r["admissionP999Ns"] for r in results]),
                    "gcCountMedian": median([r["gcCount"] for r in results]),
                    "gcTimeMsMedian": median([r["gcTimeMs"] for r in results]),
                    "heapAfterBytesMedian": median([r["heapAfterBytes"] for r in results]),
                    "reportMsMedian": median([r.get("reportNs", 0) / 1e6 for r in results]),
                    "processCpuSecondsMedian": median(cpu), "maxRssMiB": max(rss),
                    "admissionP99NsMedian": median(admissions), "freezeMsMedian": median(freezes)}
            summary.append(item)
            lines.append(f"| {key[0]} | {key[1] or 'unlimited'} | {key[2]} | {key[3]} | {key[4]} "
                         f"| {mode} | {'yes' if profiled else 'no'} | {median(rates):,.1f} "
                         f"[{min(rates):,.1f}, {max(rates):,.1f}] | "
                         f"{median(allocations) if allocations else 0:,.1f} | {median(cpu):.3f} "
                         f"| {max(rss):.1f} | {median(admissions):,.0f} | {median(freezes):.3f} |")
    comparisons = []
    lines += ["", "## Paired comparisons", "",
              "Each delta is calculated within a repeat before taking the median. Positive throughput "
              "delta means the second mode completed fewer Actions/s.", "",
              "| VU | Target/s | Keys | Scenarios | Workload | Comparison | Throughput loss % | "
              "B/Action difference |",
              "|---:|---:|---:|---:|---|---|---:|---:|"]
    for key, modes in sorted(groups.items()):
        for before, after, label in [
            (("B", False), ("C", False), "C vs B"),
            (("B", False), ("B", True), "B JFR vs plain"),
            (("C", False), ("C", True), "C JFR vs plain"),
        ]:
            left = {r["repeat"]: r["result"] for r in modes.get(before, [])}
            right = {r["repeat"]: r["result"] for r in modes.get(after, [])}
            losses, allocations = [], []
            for repeat in sorted(left.keys() & right.keys()):
                a, b = left[repeat], right[repeat]
                if not a["actions"] or not b["actions"]:
                    continue
                a_rate, b_rate = a["actions"] / a["elapsedNs"], b["actions"] / b["elapsedNs"]
                losses.append(100 * (1 - b_rate / a_rate))
                allocations.append(b["allocatedBytes"] / b["actions"] - a["allocatedBytes"] / a["actions"])
            if losses:
                comparisons.append({"case": key, "comparison": label, "throughputLossPercentByRepeat": losses,
                                    "allocationDifferenceBytesPerActionByRepeat": allocations})
                lines.append(f"| {key[0]} | {key[1] or 'unlimited'} | {key[2]} | {key[3]} | {key[4]} "
                             f"| {label} | {median(losses):.2f} | {median(allocations):.1f} |")
    write_json(directory / "comparisons.json", comparisons)
    lines += ["", "## JFR monitor waits", "",
              "Execution phase only. Counts include waits of at least 1 ms. Summed thread wait "
              "can exceed elapsed wall time.", "",
              "| Fork | VU | Target/s | Mode | RunControl events | Wait ms | CPU samples |",
              "|---|---:|---:|---|---:|---:|---:|"]
    for row in rows:
        if "jfrExecution" not in row:
            continue
        jfr = row["jfrExecution"]
        lines.append(f"| {row['name']} | {row['users']} | {row['rate'] or 'unlimited'} | {row['mode']} "
                     f"| {jfr['runControlMonitorEvents']} | {jfr['runControlWaitNs'] / 1e6:.3f} "
                     f"| {jfr['executionSamples']} |")
    lines += ["", "## Interpretation", "",
              "Mode A is the direct-body reference, B retains Runner coordination with the observer "
              "disabled, and C uses the standard observer. Compare C against B for incremental "
              "accounting cost. Compare profiled against unprofiled B and C for observer overhead. "
              "JFR waits below 1 ms are excluded. Monitor durations are summed across threads and can "
              "exceed wall time. JFR event attribution is by event start time. "
              "No universal pass threshold is applied.", "",
              "Per-fork JSON includes latency percentiles, offered/late/skipped counts, CPU, allocations, "
              "heap and GC. Process samples cover the entire JVM lifetime. JFR summaries separate "
              "execution, freeze, report and other time when phase timestamps are available."]
    write_json(directory / "summary.json", summary)
    (directory / "summary.md").write_text("\n".join(lines) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, help="New evidence directory outside the checkout")
    parser.add_argument("--classpath", help="Prebuilt diagnostic classpath")
    parser.add_argument("--users", type=parse_list, default=[1, 8, 64, 256, 1024])
    parser.add_argument("--rates", type=parse_list, help="Fixed total Actions/s; default derives from pilot")
    parser.add_argument("--keys", type=parse_list, default=[1, 16, 256])
    parser.add_argument("--scenarios", type=parse_list, default=[1, 8])
    parser.add_argument("--rate-sweep-users", type=int, help="VU count for the rate sweep; defaults to 64 if present, otherwise the maximum")
    parser.add_argument("--mixed", action="store_true", help="Include mixed success, error and cancellation workload")
    parser.add_argument("--duration-ms", type=int, default=3000)
    parser.add_argument("--warmup-ms", type=int, default=2000)
    parser.add_argument("--pilot-ms", type=int, default=1000)
    parser.add_argument("--repeats", type=int, default=2, help="Even count for reverse-order pairs")
    parser.add_argument("--heap", default="1g")
    parser.add_argument("--timeout", type=int, default=180, help="Per JVM timeout in seconds")
    parser.add_argument("--pilot-only", action="store_true")
    parser.add_argument("--no-jfr", action="store_true", help="Skip profiling; evidence is incomplete")
    args = parser.parse_args()
    if min(args.duration_ms, args.pilot_ms, args.timeout, args.repeats) <= 0 or args.warmup_ms < 0:
        parser.error("Durations, timeout and repeats must be positive; warmup can be zero")
    if args.repeats % 2:
        parser.error("Use an even repeat count for counterbalanced order")
    output = (args.output or ROOT.parent / "blaster-results" /
              ("met01-" + time.strftime("%Y%m%dT%H%M%SZ", time.gmtime()) + "-" +
               os.urandom(3).hex())).resolve()
    if output == ROOT or ROOT in output.parents:
        parser.error("Evidence must be outside the checkout")
    output.mkdir(parents=True, exist_ok=False)
    print(f"Evidence: {output}", flush=True)
    sampler = HostSampler()
    manifest = {"environment": environment(sampler), "arguments": {
        key: str(value) if isinstance(value, Path) else value for key, value in vars(args).items()},
        "startedEpochNs": time.time_ns(), "rows": []}
    manifest_path = output / "run.json"
    write_json(manifest_path, manifest)
    try:
        classpath = args.classpath or classpath_from_gradle(output)
        config = None if args.no_jfr or args.pilot_only else create_jfc(output)
        # One fresh JVM per calibration point. Pilot values are never pooled with measured forks.
        for user in args.users:
            row = run_case(args, output, sampler, classpath, config, f"pilot-u{user}", "C", user, 0,
                           1, 1, "success", False, duration=args.pilot_ms)
            row["pilot"] = True
            manifest["rows"].append(row)
            write_json(manifest_path, manifest)
        pilot_rates = [row["result"]["actions"] * 1e9 / row["result"]["elapsedNs"]
                       for row in manifest["rows"]]
        if not pilot_rates or min(pilot_rates) <= 0:
            raise RuntimeError("Pilot did not complete any Actions")
        rates = args.rates or sorted({max(1, int(min(pilot_rates) * fraction)) for fraction in (0.1, 0.5)})
        manifest["fixedRates"] = rates
        manifest["pilotThroughputByUsers"] = dict(zip(args.users, pilot_rates))
        write_json(manifest_path, manifest)
        if not args.pilot_only:
            sweep_users = args.rate_sweep_users or (64 if 64 in args.users else max(args.users))
            if sweep_users not in args.users:
                parser.error("--rate-sweep-users must be one of --users")
            cases = case_matrix(args.users, rates, args.keys, args.scenarios, sweep_users, args.mixed)
            manifest["cases"] = cases
            for index, (users, rate, keys, scenarios, workload) in enumerate(cases):
                for repeat in range(args.repeats):
                    order = [("A", False), ("B", False), ("C", False)]
                    if not args.no_jfr:
                        order += [("C", True), ("B", True)]
                    if repeat % 2:
                        order.reverse()
                    for mode, profiled in order:
                        name = f"case{index:03d}-r{repeat}-{mode}-{'jfr' if profiled else 'plain'}"
                        row = run_case(args, output, sampler, classpath, config, name, mode, users,
                                       rate, keys, scenarios, workload, profiled)
                        row["repeat"] = repeat
                        manifest["rows"].append(row)
                        write_json(manifest_path, manifest)
            report(manifest["rows"], output)
        manifest["completed"] = True
    except BaseException as exc:
        manifest["completed"] = False
        manifest["failure"] = repr(exc)
        raise
    finally:
        manifest["endedEpochNs"] = time.time_ns()
        write_json(manifest_path, manifest)
    print(f"Completed: {output}", flush=True)


if __name__ == "__main__":
    main()
