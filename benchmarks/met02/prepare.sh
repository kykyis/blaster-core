#!/usr/bin/env bash
# Build the two classpaths without replacing any product class.
set -euo pipefail
out=${1:?new absolute path required}
[[ $out = /* ]]
python3 -B benchmarks/met02/checkout.py
mkdir "$out"
export PATH="${JAVA_HOME:?JDK 25 required}/bin:$PATH"
here=benchmarks/met02
base=blaster-core/src/main/java/io/blaster/core/internal/measurement/HttpMeasurements.java
git rev-parse HEAD HEAD^{tree} > "$out/revision.txt"
git status --porcelain > "$out/status.txt"
java -version 2> "$out/java.txt"
grep -q 'version "25\.' "$out/java.txt"
./gradlew --offline -q -I benchmarks/met01/stock.gradle :blaster-core:met01StockClasspath \
  :blaster-core:metricsDiagnosticClasspath > "$out/classpaths.log"
stock=$(grep '^/' "$out/classpaths.log")
diag=$(sed -n 's/^METRICS_CLASSPATH=//p' "$out/classpaths.log")
test -n "$diag"
printf '%s\n' "$stock" > "$out/runtime.cp"
printf '%s\n' "$diag" > "$out/diagnostic.cp"

cp "$base" "$out/HttpMeasurements.java"
python3 -B blaster-core/src/metricsDiagnostic/overlay/prepare.py . "$here/candidate.patch" "$out/source"
candidate=$out/source/io/blaster/core/internal/measurement/HttpMeasurements.java
mkdir "$out/stock" "$out/candidate" "$out/probes"
javac -cp "$stock" -d "$out/stock" "$out/HttpMeasurements.java"
javac -cp "$stock" -d "$out/candidate" "$candidate"
javac -cp "$stock" -d "$out/probes" "$here"/Oracle*.java "$here"/Cut*.java
cancel=benchmarks/met01/cancel
python3 -B "$cancel/prepare.py" . "$out/cancel-source"
javac -cp "$stock" -d "$out/cancel" "$out"/cancel-source/io/blaster/core/internal/runtime/*.java \
  "$cancel/CancellationEvents.java" "$cancel/CancelProbe.java" "$cancel/CancelAnalyze.java"
javac -cp "$stock" -d "$out/probes" "$here/memory/MemoryExperiment.java"
for variant in stock candidate; do
  python3 -B - "$out/$variant" <<'PYTHON'
import hashlib, sys
from pathlib import Path
root = Path(sys.argv[1])
target = root / "io/blaster/core/internal/measurement/HttpMeasurements.class"
root.with_suffix(".sha256").write_text(hashlib.sha256(target.read_bytes()).hexdigest() + "\n")
PYTHON
  arm=A
  if [[ $variant == candidate ]]; then arm=B; fi
  cp="$out/probes:$out/$variant:$stock"
  java -cp "$cp" Oracle "$arm" | tee "$out/$variant-oracle.log"
  java -cp "$cp" io.blaster.core.run.CutProbe | tee "$out/$variant-cut.log"
done
MET02_CLASSES="$out/candidate" ./gradlew --offline -I "$here/replay.gradle" \
  :blaster-api:test :blaster-core:test :blaster-core:singleWriteReplay > "$out/replay.log"
printf 'PASS\n' > "$out/correctness.txt"
