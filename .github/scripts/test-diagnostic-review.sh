#!/usr/bin/env bash
# Exercise the review on a disposable working tree. Keep the developer's reports untouched.
set -euo pipefail
checkout=$(mktemp -d)
trap 'rm -rf -- "$checkout"' EXIT
git ls-files -z | tar -cf - --null -T - | tar -xf - -C "$checkout"
cd "$checkout"
unset GITHUB_STEP_SUMMARY
review() {
    ./gradlew --offline reviewDiagnostics "$@" > review.log 2>&1
}

reject() {
    local expected=$1
    shift
    if review "$@"; then
        echo "Unexpected acceptance of $expected" >&2
        exit 1
    fi
    grep -F "$expected" review.log || { tail -35 review.log; exit 1; }
}

accept() {
    review "$@" || { tail -35 review.log; exit 1; }
    grep -F 'Diagnostic review passed' review.log
}

# Populate local evidence and verify that the decision still runs on a warm build.
accept
accept
for name in readabilityReport readabilityTestsReport readabilityToolingReport readabilityStandaloneReport \
        readabilityStarterReport spotBugsBlasterCore spotBugsBlasterHttpNetty spotBugsBlasterDataJdbc \
        forbiddenClockScan forbiddenExecutorScan forbiddenResourceScan architecture-tests:runtimeCoverageInventory; do
    grep -Fx "> Task :$name UP-TO-DATE" review.log
done
grep -Fx '> Task :reviewDiagnostics' review.log
reject 'SKIPPED readabilityTestsReport' -x readabilityTestsReport
reject 'SKIPPED runtimeCoverageInventory' -x :architecture-tests:runtimeCoverageInventory

# Missing evidence and a tampered XML file require regeneration, not reuse.
rm build/diagnostic-review/forbiddenClockScan.json
echo '<broken' > build/reports/spotbugs/blaster-data-jdbc.xml
accept
grep -Fx '> Task :forbiddenClockScan' review.log
grep -Fx '> Task :spotBugsBlasterDataJdbc' review.log

# Even a same-size edit with a restored timestamp must invalidate the affected scope.
cat > RepeatProbe.java <<'JAVA'
class RepeatProbe {
    void block() {
        int i = 0;
        i++;
        i++;
        i++;
        i++;
        i++;
        i++;
        i++;
        /**/
    }
}
JAVA
accept
grep -Fx '> Task :readabilityToolingReport' review.log
grep -Fx '> Task :readabilityTestsReport UP-TO-DATE' review.log
python3 - <<'PYTHON'
import os
from pathlib import Path
path = Path('RepeatProbe.java')
before = path.stat()
path.write_bytes(path.read_bytes().replace(b'/**/', b'i++;'))
os.utime(path, ns=(before.st_atime_ns, before.st_mtime_ns))
PYTHON
reject 'Unapproved DenseStatementBlock'
rm RepeatProbe.java
accept
cp build/reports/readability/cognitive-20-tests.xml old.xml

# Preserve both the source size and timestamp so Gradle's normal file
# snapshots cannot distinguish these edits from the original source.
clock=blaster-core/src/main/java/io/blaster/core/internal/time/NanoClock.java
cp -p "$clock" saved-clock.txt
mutate_clock() {
    python3 - "$clock" "$1" <<'PYTHON'
import os
from pathlib import Path
import sys

path = Path(sys.argv[1])
before = path.stat()
old = b'        return source.getAsLong();'
replacements = {
    'clock': b'return System.currentTimeMillis();',
    'spotbugs': b'return ((Long)null);'.ljust(len(old)),
}
new = replacements[sys.argv[2]]
content = path.read_bytes()
assert len(old) == len(new) and content.count(old) == 1
path.write_bytes(content.replace(old, new))
os.utime(path, ns=(before.st_atime_ns, before.st_mtime_ns))
PYTHON
}

mutate_clock clock
reject 'SKIPPED :blaster-core:compileJava' -x :blaster-core:compileJava
reject 'Unapproved java.lang.System#currentTimeMillis()'
reject 'Unapproved java.lang.System#currentTimeMillis()' -PfreshDiagnosticReview=true
cp -p saved-clock.txt "$clock"
accept
accept -PfreshDiagnosticReview=true

# A definite null unboxing is reported by the configured SpotBugs rules.
mutate_clock spotbugs
reject 'Unapproved NP_ALWAYS_NULL'
reject 'Unapproved NP_ALWAYS_NULL' -PfreshDiagnosticReview=true
cp -p saved-clock.txt "$clock"
accept
accept -PfreshDiagnosticReview=true
rm saved-clock.txt

cat >> build.gradle <<'GRADLE'

tasks.named('readabilityTestsReport') {
    onlyIf { !providers.gradleProperty('skipScan').isPresent() }
}

tasks.named('reviewDiagnostics') {
    doFirst {
        def report = file('build/reports/readability/cognitive-20-tests.xml')
        switch (providers.gradleProperty('fault').orNull) {
            case 'empty': report.text = ''; break
            case 'broken': report.text = '<broken'; break
            case 'stale': report.bytes = file('old.xml').bytes; break
            case 'input': file('LateInput.java').text = 'class LateInput {}'; break
        }
    }
}
GRADLE
reject 'SKIPPED readabilityTestsReport' -PskipScan
reject 'Missing or empty' -Pfault=empty
reject 'Stale readabilityTestsReport' -Pfault=broken
reject 'Stale readabilityTestsReport' -Pfault=stale
reject 'Stale readabilityToolingReport inputs' -Pfault=input
rm LateInput.java

fixture=gradle/quality/fixtures/readability/DenseFixtures.java
sed 's/DenseFixtures/UnexpectedBlocks/g' "$fixture" > UnexpectedBlocks.java
reject 'Unapproved DenseStatementBlock'
sed 's/class UnexpectedBlocks/@SuppressWarnings("PMD") class UnexpectedBlocks/' UnexpectedBlocks.java > changed.txt
mv changed.txt UnexpectedBlocks.java
reject 'Unapproved PMD suppression'
rm UnexpectedBlocks.java

source=blaster-api/src/main/java/io/blaster/api/context/UserContext.java
cp "$source" original.txt
python3 - "$source" <<'PY'
from pathlib import Path
import sys
source = Path(sys.argv[1])
text = source.read_text()
needle = 'this.vars = new UserVariables(state);'
assert text.count(needle) == 1
source.write_text(text.replace(needle, 'java.util.Objects.requireNonNull(state);\n        ' + needle))
PY
reject 'Expected exactly one approved'
mv original.txt "$source"

cp gradle/quality/forbidden-clock.txt saved.txt
cp gradle/quality/fixtures/forbidden-invalid.txt gradle/quality/forbidden-clock.txt
reject 'methodMissingFromJdk25'
mv saved.txt gradle/quality/forbidden-clock.txt

review || { tail -35 review.log; exit 1; }
grep -F 'Diagnostic review passed' review.log
