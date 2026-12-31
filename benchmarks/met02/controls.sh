#!/usr/bin/env bash
# Run after the unprofiled comparison, without concurrent builds.
set -euo pipefail
build=${1:?prepared build path}
out=${2:?new absolute path}
test "$(cat "$build/correctness.txt")" = PASS
mkdir "$out"
export PATH="${JAVA_HOME:?JDK 25 required}/bin:$PATH"
runtime=$(cat "$build/runtime.cp")
diagnostic=$(cat "$build/diagnostic.cp")
export STOCK_CP="$build/stock:$diagnostic"
export CANDIDATE_CP="$build/candidate:$diagnostic"
export CANDIDATE_SOURCE="$build/source/io/blaster/core/internal/measurement/HttpMeasurements.java"
exec 2> "$out/commands.log"
set -x
for round in 1 2; do
  variants=(stock candidate)
  if [[ $round == 2 ]]; then variants=(candidate stock); fi
  for distribution in uniform skew; do
    for variant in "${variants[@]}"; do
      java -Xms1g -Xmx1g -XX:+UseG1GC -Dscenarios=4 \
        -cp "$build/probes:$build/$variant:$runtime" MemoryExperiment 256 "$distribution" SUCCESS full \
        > "$out/memory-$distribution-$round-$variant.txt"
    done
  done
  for late in false true; do
    for variant in "${variants[@]}"; do
      path="$out/stop-$late-$round-$variant"
      java --enable-native-access=ALL-UNNAMED -Xms1g -Xmx1g -XX:+UseG1GC \
        -cp "$build/cancel:$build/$variant:$runtime" CancelProbe 1024 "$late" "$path" > "$path.txt"
      java -cp "$build/cancel" CancelAnalyze "$path.jfr" >> "$path.txt"
    done
  done
done
python3 -B benchmarks/met02/profile_locks.py "$out/locks"
