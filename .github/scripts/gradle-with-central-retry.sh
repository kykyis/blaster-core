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

    # Only retry dependency transport/resolution failures. Never conceal
    # compilation, verification or test failures with another Gradle run.
    if ! grep -Eq 'Could not (GET|HEAD).*status code 429|Plugin \[id: .*\] was not found in any of the following sources:|Could not resolve (all files for configuration|plugin artifact)|Could not (GET|HEAD|download|resolve).*https?://' "$log"; then
        exit "$status"
    fi
    if (( attempt == 3 )); then
        exit "$status"
    fi

    delay=$((attempt * 15))
    echo "Gradle dependency resolution failed. Retrying in $delay seconds (attempt $((attempt + 1))/3)."
    sleep "$delay"
done
