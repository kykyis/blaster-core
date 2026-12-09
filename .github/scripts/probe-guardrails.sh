#!/usr/bin/env bash
set -euo pipefail

probe_dir=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/blaster-guardrails.XXXXXX")
trap 'rm -rf -- "$probe_dir"' EXIT
git clone --quiet --local --no-hardlinks --no-checkout . "$probe_dir/src"
git -C "$probe_dir/src" checkout --quiet --detach "$(git rev-parse HEAD)"
cd "$probe_dir/src"

scenario=blaster-api/src/main/java/io/blaster/api/Scenario.java
printf ' \n' >> "$scenario"
if ./gradlew --no-daemon --offline --no-build-cache --console=plain :spotlessCheck > "$probe_dir/format.log" 2>&1; then
    echo "Spotless accepted a damaged source file." >&2
    exit 1
fi
cat "$probe_dir/format.log"
grep -Fq 'files had format violations' "$probe_dir/format.log"
grep -Fq "$scenario" "$probe_dir/format.log"
git restore -- "$scenario"

internal_probe=blaster-bootstrap/src/main/java/io/blaster/bootstrap/ForbiddenInternalProbe.java
cat > "$internal_probe" <<'EOF'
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
rm -- "$internal_probe"

contract=blaster-config/src/test/java/io/blaster/config/RunYamlTest.java
method=reportsUnknownRootPropertyBeforeMissingRequiredProperty
grep -Fq "void $method(" "$contract"
awk -v method="$method" '
    index($0, "void " method "(") {
        print "    @org.junit.jupiter.api.Disabled(\"Controlled CI probe\")"
    }
    { print }
' "$contract" > "$probe_dir/RunYamlTest.java"
cp "$probe_dir/RunYamlTest.java" "$contract"
if ./gradlew --no-daemon --offline --no-build-cache --console=plain :blaster-config:check > "$probe_dir/contract.log" 2>&1; then
    echo "The JUnit verifier accepted a skipped required contract test." >&2
    exit 1
fi
cat "$probe_dir/contract.log"
grep -Fq ':blaster-config:verifyUnitTests FAILED' "$probe_dir/contract.log"
grep -Fq "$method" "$probe_dir/contract.log"
report=blaster-config/build/test-results/test/TEST-io.blaster.config.RunYamlTest.xml
awk -v method="$method" '
    /<testcase / {
        selected = index($0, method "(")
        if (selected) print
    }
    selected && /<skipped/ { print; skipped = 1 }
    END { exit !skipped }
' "$report"
grep -E '<testcase .*name="rejectsUnsupportedStructureWithPointers\(\)"[^>]*/>' "$report"

if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    printf '\nGuardrail probes rejected a formatting violation, a cross-project internal reference, and a skipped required contract test.\n' >> "$GITHUB_STEP_SUMMARY"
fi
