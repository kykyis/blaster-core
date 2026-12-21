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

review || { tail -35 review.log; exit 1; }
grep -F 'Diagnostic review passed' review.log
cp build/reports/readability/cognitive-20-tests.xml old.xml
reject 'SKIPPED readabilityTestsReport' -x readabilityTestsReport

cat >> build.gradle <<'GRADLE'

tasks.named('reviewDiagnostics') {
    doFirst {
        def report = file('build/reports/readability/cognitive-20-tests.xml')
        switch (providers.gradleProperty('fault').orNull) {
            case 'empty': report.text = ''; break
            case 'broken': report.text = '<broken'; break
            case 'stale': report.bytes = file('old.xml').bytes; break
        }
    }
}
GRADLE
reject 'Missing or empty' -Pfault=empty
reject 'Stale readabilityTestsReport' -Pfault=broken
reject 'Stale readabilityTestsReport' -Pfault=stale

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
