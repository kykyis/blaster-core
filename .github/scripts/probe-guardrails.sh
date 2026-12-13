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
require_test_case GRX-08 architecture-tests io.blaster.architecture.DependencyBoundariesTest \
    rejectsDirectAdapterImplementationReference productionDependenciesFollowTheModuleAndLibraryContracts
require_test_case GRX-29 architecture-tests io.blaster.architecture.CoreComponentGraphTest \
    productionComponentsAreAcyclic allowsAcyclicChain
require_test_case GRC-04 blaster-config io.blaster.config.RunYamlTest \
    reportsUnknownRootPropertyBeforeMissingRequiredProperty rejectsUnsupportedStructureWithPointers

require_gradle_failure() {
    local probe=$1 expected=$2
    shift 2
    local log="$probe_dir/$probe.log"
    if ./gradlew --no-daemon --offline --no-build-cache --console=plain "$@" > "$log" 2>&1; then
        cat "$log"
        echo "The $probe probe unexpectedly passed." >&2
        exit 1
    fi
    cat "$log"
    grep -Fq "$expected" "$log"
}

core=blaster-core/src/main/java/io/blaster/core
cycle_source="$core/internal/time/CycleProbe.java"
graph_report=architecture-tests/build/test-results/test/TEST-io.blaster.architecture.CoreComponentGraphTest.xml
write_cycle() {
    local target=$1
    cat > "$cycle_source" <<EOF
package io.blaster.core.internal.time;

final class CycleProbe {
    io.blaster.core.internal.$target dependency;
}
EOF
}

probe_cycle() {
    local name=$1 target=$2 path=$3
    write_cycle "$target"
    require_gradle_failure "$name" 'productionComponentsAreAcyclic() FAILED' :architecture-tests:test
    grep -Fq "Core component cycle: $path" "$graph_report"
    grep -F 'CycleProbe.dependency' "$graph_report" | grep -F "$target" > /dev/null
    rm -- "$cycle_source"
}

probe_cycle direct-cycle data.PoolBindings 'internal.data -&gt; internal.time -&gt; internal.data'
probe_cycle indirect-cycle measurement.LatencyAccumulator \
    'internal.execution -&gt; internal.time -&gt; internal.measurement -&gt; internal.execution'

require_linux_failure() {
    local log="$probe_dir/$1.log" expected=$2
    if GITHUB_STEP_SUMMARY= python3 .github/scripts/verify-core.py linux > "$log" 2>&1; then
        echo "Linux verification accepted $1." >&2
        exit 1
    fi
    cat "$log"
    grep -Fq "$expected" "$log"
    grep -Fq 'Required result **failed**' "$log"
}

write_cycle data.PoolBindings
printf "\ntasks.named('test', Test) { ignoreFailures = true }\n" >> architecture-tests/build.gradle
require_linux_failure ignored-cycle 'JUnit failures or errors in io.blaster.architecture.CoreComponentGraphTest'
grep -Fq 'CoreComponentGraphTest.productionComponentsAreAcyclic()' "$probe_dir/ignored-cycle.log"
grep -Fq '<failure ' "$graph_report"
git restore -- architecture-tests/build.gradle
rm -- "$cycle_source"

# An error element must fail verification even when the suite counters are wrong.
cat >> architecture-tests/build.gradle <<'EOF'
tasks.named('test', Test) {
    doLast {
        def xml = reports.junitXml.outputLocation.file('TEST-ErrorProbe.xml').get().asFile
        xml.text = '''<testsuite name="ErrorProbe" tests="1" failures="0" errors="0" skipped="0">
            <testcase classname="ErrorProbe" name="broken"><error message="probe"/></testcase>
        </testsuite>'''
    }
}
EOF
require_gradle_failure junit-error 'JUnit failures or errors in ErrorProbe' :architecture-tests:check
git restore -- architecture-tests/build.gradle

graph_test=architecture-tests/src/test/java/io/blaster/architecture/CoreComponentGraphTest.java
python3 - "$graph_test" "$probe_dir/missing-case.java" <<'PYTHON'
from pathlib import Path
import re
import sys

source, missing = map(Path, sys.argv[1:])
text = source.read_text(encoding='utf-8')
case = re.compile(r'^    @Test\n    void productionComponentsAreAcyclic\(\)[^{]*\{.*?^    }\n', re.M | re.S)
match, = case.finditer(text)
missing.write_text(text[:match.start()] + text[match.end():], encoding='utf-8')
empty = match.group().split('{', 1)[0] + '{\n    }\n'
source.write_text(text[:match.start()] + empty + text[match.end():], encoding='utf-8')
PYTHON
write_cycle data.PoolBindings
require_linux_failure empty-cycle-case ':architecture-tests:verifyCoreComponentGraph FAILED'
grep -Fq 'Core component cycle: internal.data -> internal.time -> internal.data' "$probe_dir/empty-cycle-case.log"
grep -Fq 'CycleProbe.dependency' "$probe_dir/empty-cycle-case.log"
grep -Fq '| `:architecture-tests:verifyUnitTests` | passed |' "$probe_dir/empty-cycle-case.log"
rm -- "$cycle_source"

cp "$probe_dir/missing-case.java" "$graph_test"
require_gradle_failure missing-cycle-case 'GRX-29 io.blaster.architecture.CoreComponentGraphTest.productionComponentsAreAcyclic()' \
    :architecture-tests:check
git restore -- "$graph_test"

mkdir "$core/unknown"
printf 'package io.blaster.core.unknown;\n\nfinal class UnknownComponent {}\n' > "$core/unknown/UnknownComponent.java"
require_gradle_failure unknown-component 'productionComponentsAreAcyclic() FAILED' :architecture-tests:test
grep -Fq 'Unclassified Core package: io.blaster.core.unknown' "$graph_report"
rm -- "$core/unknown/UnknownComponent.java"
rmdir "$core/unknown"

printf "\ninclude 'architecture-fixture'\n" >> settings.gradle
mkdir architecture-fixture
printf "plugins { id 'java-library' }\n" > architecture-fixture/build.gradle
require_gradle_failure architecture-scope 'unclassified [:architecture-fixture]' :architecture-tests:check
git restore -- settings.gradle
rm -- architecture-fixture/build.gradle
rmdir architecture-fixture

printf "\ndependencies { implementation project(':blaster-http-api') }\n" >> blaster-data-local/build.gradle
require_gradle_failure declared-edge ':blaster-data-local implementation :blaster-http-api 1' :architecture-tests:check
git restore -- blaster-data-local/build.gradle

# Populate the JUnit output first so the verifier must reject reports from an earlier build.
./gradlew --no-daemon --offline --no-build-cache --console=plain :blaster-config:check
test -s blaster-config/build/test-results/test/TEST-io.blaster.config.RunYamlTest.xml
not_run='Required test task :blaster-config:test did not run'
require_gradle_failure excluded-test "$not_run" :blaster-config:check -x :blaster-config:test
printf "\nproject(':blaster-config').tasks.named('test') { enabled = false }\n" >> build.gradle
require_gradle_failure disabled-test "$not_run" :blaster-config:check
grep -Fq ':blaster-config:test SKIPPED' "$probe_dir/disabled-test.log"
git restore -- build.gradle

printf "\nproject(':blaster-api').sourceSets.test.java.setSrcDirs([])\n" >> build.gradle
require_gradle_failure no-test-source 'Required test task :blaster-api:test did not run' :blaster-api:check
grep -Fq ':blaster-api:test NO-SOURCE' "$probe_dir/no-test-source.log"
git restore -- build.gradle

printf "\nspotless { java { targetExclude '%s' } }\n" "$scenario" >> build.gradle
require_gradle_failure narrowed-format "Java file missing from Spotless inputs: $scenario" :spotlessCheck
git restore -- build.gradle

require_gradle_failure ide-hook 'spotlessIdeHook is only for spotlessApply' :spotlessCheck -PspotlessIdeHook

# A successful build with skipped architecture checks must still fail Linux verification.
printf "\ntasks.named('verifyDeclaredDependencies') { enabled = false }\n" >> architecture-tests/build.gradle
printf "\ntasks.named('verifyCoreComponentGraph') { enabled = false }\n" >> architecture-tests/build.gradle
log="$probe_dir/skipped-dependencies.log"
if GITHUB_STEP_SUMMARY= python3 .github/scripts/verify-core.py linux > "$log" 2>&1; then
    echo "Linux verification accepted a skipped dependency check." >&2
    exit 1
fi
cat "$log"
grep -Fq 'BUILD SUCCESSFUL' "$log"
grep -Fq '| `:architecture-tests:verifyDeclaredDependencies` | SKIPPED |' "$log"
grep -Fq '| `:architecture-tests:verifyCoreComponentGraph` | SKIPPED |' "$log"
grep -Fq 'Required result **failed**' "$log"
git restore -- architecture-tests/build.gradle

if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    printf '\n- Guardrail probes passed for format, architecture, required cases A1/GRX-08/GRX-29/GRC-04, excluded/disabled/no-source test tasks, narrowed targets and IDE hook.\n' >> "$GITHUB_STEP_SUMMARY"
fi
