#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
    echo "Usage: bash build-revision.sh REVISION OUTPUT_DIRECTORY" >&2
    exit 2
fi

revision=$(git rev-parse --verify "$1^{commit}")
mkdir -p "$2"
output=$(cd "$2" && pwd)
if [[ -e "$output/source" ]]; then
    echo "Source directory already exists: $output/source" >&2
    exit 2
fi
helper=$(cd "$(dirname "$0")" && pwd)/classpath.gradle
mkdir "$output/source"
git archive "$revision" | tar -x -C "$output/source"
printf '%s\n' "$revision" > "$output/revision.txt"
git rev-parse "$revision^{tree}" > "$output/tree.txt"
(
    cd "$output/source"
    ./gradlew --offline :blaster-http-netty:jar :blaster-core:jar :blaster-http-api:jar \
        :blaster-spi:jar :blaster-api:jar > "$output/build.log" 2>&1
    ./gradlew --offline -I "$helper" -q :blaster-http-netty:probeRuntimeClasspath \
        :blaster-core:probeRuntimeClasspath > "$output/classpaths.txt" 2> "$output/classpath.log"
)
