#!/bin/bash
set -eu
source_dir=$(cd "$(dirname "$0")" && pwd)
base=${1:?pass the baseline directory containing classpath.txt and source}
output=${2:?pass a fresh output directory}
: "${JAVA_HOME:?JDK 25 required}"
mkdir -p "$output/classes" "$output/off"
classpath=$(cat "$base/classpath.txt")
source_file="$base/blaster-core/src/main/java/io/blaster/core/internal/runtime/RunControl.java"
overlay="$output/RunControl.java"
python3 - "$source_file" "$overlay" <<'PY'
from pathlib import Path
import sys
source = Path(sys.argv[1]).read_text()
old = """        var row = scenarioMetrics.get(id);
        return row == null ? measurements : (kind, name) -> measurements.start(kind, name, row.measurements);"""
assert source.count(old) == 1
Path(sys.argv[2]).write_text(source.replace(old, "        return ActionObserver.NONE;"))
PY
"$JAVA_HOME/bin/javac" -cp "$classpath" -d "$output/off" "$overlay"
"$JAVA_HOME/bin/javac" -cp "$classpath" -d "$output/classes" "$source_dir/ObserverProbe.java"
run() {
    label=$1
    enabled=$2
    shift 2
    if [ "$enabled" = true ]; then
        selected="$output/classes:$classpath"
    else
        selected="$output/classes:$output/off:$classpath"
    fi
    "$JAVA_HOME/bin/java" -Xms1g -Xmx1g -XX:+UseG1GC -cp "$selected" ObserverProbe "$enabled" "$@" \
        > "$output/$label.csv" 2> "$output/$label.stderr"
}
run C1 true 1 64 256
run B1 false 1 64 256
run B2 false 256 1 64
run C2 true 256 1 64
