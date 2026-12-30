"""Compile diagnostic-only monitor timers on top of a matching Core classpath."""
import argparse
import os
from pathlib import Path
import subprocess


# The anchors select the critical section body AFTER monitor entry. They are
# intentionally exact: refuse a changed implementation until reviewed.
SECTIONS = {
    "measurement/HttpMeasurements.java": {
        "start": "public Measurement start(String kind, String name, HttpMeasurements scenario)",
        "attempt": "public void attempt()",
        "finish": "public boolean finish(Status status, String reason, long durationNanos)",
        "freeze": "public HttpMetricsSnapshot freeze(Optional<Duration> duration)",
    },
    "runtime/RunControl.java": {
        "admit": "public synchronized boolean admit(BooleanSupplier condition)",
        "actionRecord": "synchronized void record(ActionObserver.Measurement measurement, ActionResult<?> action)",
        "iterationRecord": "synchronized void recordIteration(String id, IterationResult iteration, long dueAt)",
        "stop": "public synchronized void stop()",
        "report": "public synchronized List<Failure> finish()",
    },
}


def instrument(source, signature, phase, explicit_lock):
    if source.count(signature) != 1:
        raise ValueError(f"Expected exactly one {signature}")
    start = source.index("{", source.index(signature)) + 1
    if explicit_lock:
        lock = "synchronized (lock) {"
        if not source[start:].lstrip().startswith(lock):
            raise ValueError(f"Expected synchronized block in {signature}")
        start = source.index(lock, start) + len(lock)
    depth = 1
    end = start
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    # Keep nested finishes: actionRecord includes finish; report includes freeze.
    sample_all = str(phase in ("stop", "report", "freeze")).lower()
    return (source[:start] +
            f'\nvar sample = io.blaster.core.internal.profile.HoldSample.start("{phase}", {sample_all});\ntry {{' +
            source[start:end - 1] + '} finally { if (sample != null) sample.commit(); }\n' +
            source[end - 1:])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repo", type=Path)
    parser.add_argument("classpath", help="Core runtime classpath built from repo")
    parser.add_argument("output", type=Path, help="new directory for patched sources and classes")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=False)
    sources = []
    for path, phases in SECTIONS.items():
        src = args.repo / "blaster-core/src/main/java/io/blaster/core/internal" / path
        content = src.read_text()
        for phase, signature in phases.items():
            content = instrument(content, signature, phase, path.startswith("measurement/"))
        dest = args.output / src.name
        dest.write_text(content)
        sources.append(dest)

    helper = Path(__file__).with_name("HoldSample.java")
    subprocess.run([Path(os.environ["JAVA_HOME"]) / "bin/javac", "-cp", args.classpath,
                    "-d", args.output, helper, *sources], check=True)


if __name__ == "__main__":
    main()
