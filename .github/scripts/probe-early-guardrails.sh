#!/usr/bin/env bash
set -euo pipefail

probe_dir=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/blaster-guardrails.XXXXXX")
trap 'rm -rf -- "$probe_dir"' EXIT
git clone --quiet --local --no-hardlinks --no-checkout . "$probe_dir/src"
git -C "$probe_dir/src" checkout --quiet --detach "$(git rev-parse HEAD)"
cd "$probe_dir/src"

scenario=blaster-api/src/main/java/io/blaster/api/Scenario.java
printf ' \n' >> "$scenario"
if ./gradlew --no-daemon --offline --no-build-cache --console=plain -PearlyFormatCheck :spotlessJavaCheck > "$probe_dir/format.log" 2>&1; then
    echo "The early formatter accepted a damaged source file." >&2
    exit 1
fi
cat "$probe_dir/format.log"
grep -Fq 'files had format violations' "$probe_dir/format.log"
grep -Fq "$scenario" "$probe_dir/format.log"
git restore -- "$scenario"

cat > blaster-bootstrap/src/main/java/io/blaster/bootstrap/ForbiddenInternalProbe.java <<'EOF'
package io.blaster.bootstrap;

final class ForbiddenInternalProbe {
    io.blaster.core.internal.time.NanoClock clock;
}
EOF
if ./gradlew --no-daemon --offline --no-build-cache --console=plain :architecture-tests:test > "$probe_dir/architecture.log" 2>&1; then
    echo "The architecture tests accepted a cross-project internal reference." >&2
    exit 1
fi
cat "$probe_dir/architecture.log"
report=architecture-tests/build/test-results/test/TEST-io.blaster.architecture.InternalBoundariesTest.xml
grep -Eq 'ForbiddenInternalProbe \(:blaster-bootstrap\).*NanoClock \(:blaster-core\)' "$report"

if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    printf '\nEarly guardrail probes rejected a formatting violation and a cross-project internal reference.\n' >> "$GITHUB_STEP_SUMMARY"
fi
