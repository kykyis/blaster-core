#!/usr/bin/env bash
# The primary case is fixed before the pilot. Other workloads check sensitivity.
set -euo pipefail
out=${1:?absolute experiment directory}
here=benchmarks/met02
build="$out/build"
test -f "$out/pilot/complete.txt"
test -f "$out/pilot.json"
mkdir "$out/evaluation"
dest="$out/evaluation"
exec > "$dest/progress.log" 2>&1
trap 'echo "Exit $? at $(date -u)"' EXIT
set -x
export PATH="${JAVA_HOME:?JDK 25 required}/bin:$PATH"
per_session=$(python3 - "$out/pilot.json" <<'PY'
import json, math, sys
pilot = json.load(open(sys.argv[1]))
if pilot["minimumEffect"] != .05 or len(pilot["cases"]) != 1:
    raise ValueError("Expected the 5% primary pilot")
metrics = pilot["cases"][0]["metrics"]
required = max(metrics[key]["suggestedBalancedBlocks"] for key in ("throughput", "cpuPerAction"))
print(2 * math.ceil(required / 4))
PY
)
echo "$per_session" > "$dest/blocks-per-session.txt"
for session in 1 2; do
  if [[ $session == 2 ]]; then sleep 30; fi
  python3 -B "$here/series.py" "$build" "$dest/main$session" --session "main$session" \
    --seed "$((62000 + session))" --case 64,4,0,success --blocks "$per_session"
  python3 -B "$here/analyze.py" "$dest/main$session/forks.jsonl" > "$dest/main$session.json"
done
cat "$dest"/main{1,2}/forks.jsonl > "$dest/primary.jsonl"
python3 -B "$here/analyze.py" "$dest/primary.jsonl" > "$dest/primary.json"

# Unpaced and matched paced controls, with a separate mixed-outcome case.
python3 -B "$here/series.py" "$build" "$dest/secondary" --session secondary --blocks 2 --seed 62003 \
  --case 64,1,0,success --case 256,1,0,success --case 256,4,0,success \
  --case 64,1,50000,success --case 64,4,50000,success \
  --case 256,1,50000,success --case 256,4,50000,success --case 64,4,0,mixed
python3 -B "$here/analyze.py" "$dest/secondary/forks.jsonl" > "$dest/secondary.json"
python3 -B "$here/verify.py" "$out"
bash "$here/controls.sh" "$build" "$dest/controls"
for variant in stock candidate; do
  export MET02_CLASSES="$build/$variant"
  touch "$dest/$variant-start"
  ./gradlew --offline -I "$here/jmh.gradle" :benchmarks:jmhSmoke :benchmarks:jmh > "$dest/$variant-jmh.log" 2>&1
  mkdir "$dest/$variant-jmh"
  find benchmarks/build/reports/jmh -name '*.json' -newer "$dest/$variant-start" -exec cp {} "$dest/$variant-jmh/" \;
  for pass in throughput latency allocation; do test -s "$dest/$variant-jmh/$pass.json"; done
done
date -u > "$dest/complete.txt"
