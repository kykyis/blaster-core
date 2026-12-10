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

require_test_case() {
    local rule=$1 module=$2 suite=$3 method=$4 sibling=$5
    local suite_path
    suite_path=$(printf '%s' "$suite" | tr . /)
    local source="$module/src/test/java/$suite_path.java"
    local log="$probe_dir/$rule.log"
    local report="$module/build/test-results/test/TEST-$suite.xml"
    grep -Fq "void $method(" "$source"
    awk -v method="$method" '
        index($0, "void " method "(") {
            print "    @org.junit.jupiter.api.Disabled(\"Controlled CI probe\")"
        }
        { print }
    ' "$source" > "$probe_dir/disabled-test.java"
    cp "$probe_dir/disabled-test.java" "$source"
    if ./gradlew --no-daemon --offline --no-build-cache --console=plain ":$module:check" > "$log" 2>&1; then
        echo "The JUnit verifier accepted skipped test $rule $suite.$method." >&2
        exit 1
    fi
    cat "$log"
    grep -Fq ":$module:verifyUnitTests FAILED" "$log"
    grep -Fq "$rule $suite.$method()" "$log"
    awk -v method="$method" '
        /<testcase / {
            selected = index($0, "name=\"" method "()\"")
            if (selected) print
        }
        selected && /<skipped/ { print; skipped = 1 }
        END { exit !skipped }
    ' "$report"
    grep -E "<testcase .*name=\"$sibling\\(\\)\"[^>]*/>" "$report"
    git restore -- "$source"
}

require_test_case A1 architecture-tests io.blaster.architecture.InternalBoundariesTest \
    productionUsesInternalTypesOnlyWithinTheirOwningProject allowsReferencesWithinTheOwningProject
require_test_case GRC-04 blaster-config io.blaster.config.RunYamlTest \
    reportsUnknownRootPropertyBeforeMissingRequiredProperty rejectsUnsupportedStructureWithPointers

if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    printf '\nGuardrail probes rejected a formatting violation, a cross-project internal reference, and skipped required A1 and GRC-04 tests.\n' >> "$GITHUB_STEP_SUMMARY"
fi
