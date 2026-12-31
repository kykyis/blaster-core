#!/usr/bin/env bash
set -eu

# Pass the baseline checkout and a Gradle-derived runtime classpath.
ROOT=${1:?baseline checkout required}
BASE_CP=${2:?baseline runtime classpath required}
OUT=${3:?output directory required}
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OUT/classes" "$OUT/source"

python3 "$HERE/prepare.py" "$ROOT" "$OUT/source"
javac -cp "$BASE_CP" -d "$OUT/classes" \
    "$OUT/source/io/blaster/core/internal/runtime/RunControl.java" \
    "$OUT/source/io/blaster/core/internal/runtime/InterruptDelivery.java" \
    "$HERE/CancellationEvents.java"
javac -cp "$OUT/classes:$BASE_CP" -d "$OUT/classes" "$HERE/CancelProbe.java" "$HERE/CancelAnalyze.java"

{
    shasum "$ROOT/blaster-core/src/main/java/io/blaster/core/internal/runtime/RunControl.java"
    java -version 2>&1
    uname -a
    sysctl -n hw.ncpu hw.memsize 2>/dev/null || true
} > "$OUT/environment.txt"

for users in 1 8 64 256 1024; do
    for late in false true; do
        file="$OUT/n${users}-late${late}"
        java --enable-native-access=ALL-UNNAMED -Xmx1g -cp "$OUT/classes:$BASE_CP" \
            CancelProbe "$users" "$late" "$file" > "$file.txt" 2> "$file.stderr"
        java -cp "$OUT/classes" CancelAnalyze "$file.jfr" >> "$file.txt"
        cat "$file.txt"
    done
done
