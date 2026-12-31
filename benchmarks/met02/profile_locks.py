"""Profile the stock and candidate single-write diagnostic workload in separate JVMs.

Set JAVA_HOME, STOCK_CP, CANDIDATE_CP and CANDIDATE_SOURCE. The classpaths must
include metricsDiagnostic output and the matching Core runtime dependencies.
The candidate source must be the HttpMeasurements.java used by CANDIDATE_CP.
Run from the repository root with a new output directory. This is diagnostic
instrumentation and must not be used for throughput comparisons.
"""

import argparse
import collections
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "benchmarks"))
sys.path.insert(0, str(ROOT / "benchmarks/met01/hold"))
import metrics_jfr
import profile as hold_profile


WORKLOAD = ["C", "64", "2000", "1", "4", "success", "0", "1000"]
MAIN = "io.blaster.core.run.MetricsDiagnostic"
RUN_CONTROL = Path(
    "blaster-core/build/generated/sources/metricsDiagnostic/"
    "io/blaster/core/internal/runtime/RunControl.java"
)
HTTP_SOURCE = Path(
    "blaster-core/src/main/java/io/blaster/core/internal/measurement/HttpMeasurements.java"
)
HELPER = ROOT / "benchmarks/met01/hold/HoldSample.java"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def build_overlay(java_home, classpath, http_source, output):
    """Compile instrumented copies ahead of the matching classes on the classpath."""
    output.mkdir()
    sources = []
    http = http_source.read_text()
    for phase, signature in hold_profile.SECTIONS["measurement/HttpMeasurements.java"].items():
        http = hold_profile.instrument(http, signature, "http-" + phase, True)
        if phase == "freeze":
            http = http.replace('start("http-freeze", false)', 'start("http-freeze", true)')
    target = output / "HttpMeasurements.java"
    target.write_text(http)
    sources.append(target)

    control = (ROOT / RUN_CONTROL).read_text()
    # The generated diagnostic version of admit has an explicit lock and is
    # already timed by the diagnostic probe. Sample the other hot sections.
    for phase in ("actionRecord", "iterationRecord", "stop", "report"):
        signature = hold_profile.SECTIONS["runtime/RunControl.java"][phase]
        control = hold_profile.instrument(control, signature, phase, False)
    control = hold_profile.instrument(control, "private void publish(RunOutcome result)", "publish", False)
    control = control.replace('start("publish", false)', 'start("publish", true)')
    # Publication is called under the run lock; record every publication.
    target = output / "RunControl.java"
    target.write_text(control)
    sources.append(target)

    subprocess.run(
        [str(java_home / "bin/javac"), "-cp", classpath, "-d", str(output), str(HELPER),
         *(str(source) for source in sources)],
        check=True,
    )


def summarize(recording, output, jfr, log):
    """Stream JFR events into bounded histograms keyed by phase and monitor."""
    groups = {}
    command = [str(jfr), "print", "--json", "--stack-depth", "64", "--events",
               "jdk.JavaMonitorEnter,blaster.MonitorBody", str(recording)]
    with subprocess.Popen(command, stdout=subprocess.PIPE, text=True) as process:
        try:
            for event in metrics_jfr.stream_events(process.stdout):
                values = event["values"]
                kind = event["type"]
                if kind == "blaster.MonitorBody":
                    key = ("body", values["phase"])
                else:
                    stack = metrics_jfr.frames(values)
                    phase = "other"
                    for owner, method in stack:
                        if owner.endswith("/HttpMeasurements$Call") and method in ("attempt", "finish"):
                            phase = "http-" + method
                            break
                        if owner.endswith("/HttpMeasurements") and method in ("start", "freeze", "operations"):
                            phase = "http-" + method
                            break
                        if owner.endswith("/RunControl"):
                            phase = "run-" + method
                            break
                    monitor = values.get("monitorClass") or {}
                    name = monitor.get("name", "unknown") if isinstance(monitor, dict) else str(monitor)
                    key = ("wait", phase, name)
                row = groups.setdefault(key, {"count": 0, "totalNs": 0, "maxNs": 0,
                                               "histogram": collections.Counter()})
                duration = metrics_jfr.duration_ns(values.get("duration"))
                row["count"] += 1
                row["totalNs"] += duration
                row["maxNs"] = max(row["maxNs"], duration)
                shift = max(0, duration.bit_length() - 11)
                upper = ((duration + (1 << shift) - 1) >> shift) << shift
                row["histogram"][upper] += 1
            process.stdout.read()
        except BaseException:
            process.kill()
            raise
        if process.wait():
            raise RuntimeError("jfr print failed")
    if not any(key[0] == "body" for key in groups):
        raise RuntimeError("No monitor body events found; check JFR configuration")

    rows = []
    for key, row in sorted(groups.items()):
        histogram = row.pop("histogram")
        for quantile in (50, 95, 99):
            rank = (row["count"] * quantile + 99) // 100
            seen = 0
            for upper, count in sorted(histogram.items()):
                seen += count
                if seen >= rank:
                    row[f"p{quantile}Ns"] = upper
                    break
        rows.append({"kind": key[0], "phase": key[1],
                     **({"monitor": key[2]} if len(key) > 2 else {}), **row})
    results = []
    for line in log.read_text().splitlines():
        if line.startswith('{"mode":'):
            results.append(json.loads(line))
    if len(results) != 1:
        raise RuntimeError("Expected one diagnostic workload result in the log")
    result = results[0]
    timings = {name: result[name] for name in ("freezeNs", "reportNs", "elapsedNs")}
    output.write_text(json.dumps({
        "workloadTimings": timings,
        "notes": [
            "Waits are JFR JavaMonitorEnter events at the configured 100 us threshold.",
            "Body times start after acquisition and include descheduling. Hot sections are sampled "
            "at 1/1024; freeze, stop and report are always sampled.",
            "Nested body times are inclusive. Percentiles use upper histogram bounds.",
            "Warmup and measurement are pooled. Instrumentation changes contention and timing.",
            "Publication measures the synchronous publish method, not future delivery.",
        ],
        "groups": rows,
    }, indent=2) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="new directory for recordings and summaries")
    args = parser.parse_args()
    required = ("JAVA_HOME", "STOCK_CP", "CANDIDATE_CP", "CANDIDATE_SOURCE")
    missing = [name for name in required if not os.environ.get(name)]
    if missing:
        parser.error("Missing environment variables: " + ", ".join(missing))
    java_home = Path(os.environ["JAVA_HOME"]).resolve()
    candidate = Path(os.environ["CANDIDATE_SOURCE"]).resolve(strict=True)
    stock = ROOT / HTTP_SOURCE
    for source in (stock, candidate, ROOT / RUN_CONTROL):
        if not source.is_file():
            parser.error(f"Missing source: {source}")
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    config = output / "locks.jfc"
    subprocess.run([
        str(java_home / "bin/jfr"), "configure", "--input", str(java_home / "lib/jfr/profile.jfc"),
        "--output", str(config), "jdk.JavaMonitorEnter#threshold=100us",
    ], check=True)
    manifest = {"workload": [MAIN, *WORKLOAD], "javaHome": str(java_home),
                "runControlSha256": digest(ROOT / RUN_CONTROL), "arms": {}}
    for arm, source, variable in (("stock", stock, "STOCK_CP"),
                                  ("candidate", candidate, "CANDIDATE_CP")):
        classpath = os.environ[variable]
        overlay = output / (arm + "-overlay")
        build_overlay(java_home, classpath, source, overlay)
        recording = output / (arm + ".jfr")
        command = [
            str(java_home / "bin/java"), "-Xms1g", "-Xmx1g", "-XX:+UseG1GC",
            f"-XX:StartFlightRecording=filename={recording},settings={config}",
            "-cp", str(overlay) + os.pathsep + classpath, MAIN, *WORKLOAD,
        ]
        manifest["arms"][arm] = {"source": str(source), "sourceSha256": digest(source),
                                 "command": command}
        (output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
        with (output / (arm + ".log")).open("w") as log:
            subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, check=True)
        summarize(recording, output / (arm + ".json"), java_home / "bin/jfr", output / (arm + ".log"))
    print(f"Diagnostic recordings and summaries: {output}")


if __name__ == "__main__":
    main()
