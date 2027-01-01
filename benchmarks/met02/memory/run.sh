#!/usr/bin/env bash
set -euo pipefail

classpath=${1:?Pass the complete implementation classpath}
scenarios=${2:?Pass the scenario count}
keys=${3:?Pass the key count}
distribution=${4:?Pass hot, uniform, or skew}
status=${5:?Pass SUCCESS, ERROR, CANCELLED, or MIXED}
fill=${6:-full}
root=$(cd "$(dirname "$0")" && pwd)
classes=$(mktemp -d "${TMPDIR:-/tmp}/blaster-met02-memory.XXXXXX")
trap 'rm -rf "$classes"' EXIT

"${JAVA_HOME:?Set JAVA_HOME to JDK 25}/bin/javac" -cp "$classpath" -d "$classes" "$root/MemoryExperiment.java"
"$JAVA_HOME/bin/java" -Xms1g -Xmx1g "-Dscenarios=$scenarios" -cp "$classes:$classpath" \
    MemoryExperiment "$keys" "$distribution" "$status" "$fill"
