#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/../../.." && pwd)
output=${1:?Pass an absolute evidence directory}
mkdir -p "$output"
output=$(cd "$output" && pwd)
hdr=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/org.hdrhistogram/HdrHistogram/2.2.2" -name 'HdrHistogram-2.2.2.jar' -print -quit)
test -n "$hdr"
classpath="$root/blaster-core/build/classes/java/main:$root/blaster-api/build/classes/java/main:$hdr"
mkdir -p "$output/classes"
"${JAVA_HOME:?Set JAVA_HOME to JDK 25}/bin/javac" -cp "$classpath" -d "$output/classes" "$root/benchmarks/met01/memory/MemoryExperiment.java"
classpath="$output/classes:$classpath"
{
    git -C "$root" rev-parse HEAD
    git -C "$root" status --short
    "$JAVA_HOME/bin/java" -version 2>&1
    uname -a
    printf 'Heap: -Xms1g -Xmx1g; GC: JVM default; scenarios: 4; actions: 500000\n'
} > "$output/environment.txt"
run_case() {
    local scenarios=$1 keys=$2 distribution=$3 status=$4 fill=$5
    local name="s$scenarios-$keys-$distribution-$status-$fill"
    printf 'Running %s\n' "$name"
    "$JAVA_HOME/bin/java" -Xms1g -Xmx1g "-Dscenarios=$scenarios" -cp "$classpath" MemoryExperiment \
        "$keys" "$distribution" "$status" "$fill" > "$output/$name.txt" 2>&1
}

if [[ ${2:-full} == controls ]]; then
    for keys in 1 256; do
        for status in SUCCESS ERROR CANCELLED; do
            run_case 1 "$keys" uniform "$status" full
        done
    done
    for status in SUCCESS ERROR CANCELLED; do
        run_case 4 256 hot "$status" lazy
    done
else
    for keys in 1 16 256; do
        for distribution in hot uniform skew; do
            for status in SUCCESS ERROR CANCELLED; do
                run_case 4 "$keys" "$distribution" "$status" full
            done
        done
    done
fi
