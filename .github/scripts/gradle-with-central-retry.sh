#!/usr/bin/env bash
set -euo pipefail

log=$(mktemp "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/blaster-gradle.XXXXXX")
trap 'rm -f -- "$log"' EXIT

for attempt in 1 2 3; do
    status=0
    ./gradlew "$@" > "$log" 2>&1 || status=$?
    cat "$log"
    if (( status == 0 )); then
        exit 0
    fi
    if (( attempt == 3 )) || ! grep -Eq "Could not (GET|HEAD).*(repo\.maven\.apache\.org|repo1\.maven\.org).*status code 429" "$log"; then
        exit "$status"
    fi
    delay=$((attempt * 20))
    echo "Maven Central rate-limited a dependency request. Retrying in $delay seconds."
    sleep "$delay"
done
