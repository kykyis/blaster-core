#!/usr/bin/env bash
# Run from the repository root with the analyzer dependencies cached.
set -euo pipefail
export LC_ALL=C
checkout=$(mktemp -d)
trap 'rm -rf -- "$checkout"' EXIT
git ls-files -z | tar -cf - --null -T - | tar -xf - -C "$checkout"
git ls-files '*.java' | sort > "$checkout/expected.txt"
cd "$checkout"
export GITHUB_STEP_SUMMARY="$checkout/summary.md"
inventory=build/reports/readability/inputs
fixture=gradle/quality/fixtures/readability/NcssFixture.java

scan() {
    : > summary.md
    ./gradlew --offline -PreadabilityPilot=all diagnostics "$@" > scan.log || { tail -40 scan.log; exit 1; }
    test "$(grep -c '^### Static diagnostics$' summary.md)" = 1
    test "$(grep -c '^### Static diagnostics$' scan.log)" = 1
}

check_inventory() {
    cat "$inventory"/{production,tests,starter,standalone,tooling}.txt | sort | diff -u expected.txt -
}

scan readabilityFixtureReport
python3 .github/scripts/probe-readability.py --pilot all
check_inventory
grep -F 'PMD / tooling**' summary.md | grep -F 'baseline missing'
grep -F 'Forbidden APIs / clock** · 0 findings · incomplete baseline coverage' summary.md > /dev/null
grep -F 'Forbidden APIs / executor** · 0 findings · incomplete baseline coverage' summary.md > /dev/null
grep -F 'SpotBugs / blaster-core** · 0 findings' summary.md
cp summary.md first.md
scan
diff -u first.md summary.md

: > "$inventory/tooling.txt"
if check_inventory > /dev/null; then
    echo 'Missed a PMD inventory omission' >&2
    exit 1
fi

# Cross the NCSS boundary in an existing method and add a new unassigned source.
sed '/int ncss39()/,/return value;/s/return value;/value++; return value;/' "$fixture" > changed.txt
mv changed.txt "$fixture"
extra=.github/scripts/ToolingProbe.java
sed 's/NcssFixture/ToolingProbe/g' "$fixture" > "$extra"
echo "$extra" >> expected.txt
sort -o expected.txt expected.txt
scan
check_inventory
report=build/reports/readability/cognitive-20-tooling.xml
grep -F "file name=\"$extra\"" "$report"
test "$(grep -c 'rule="NcssCount".*method="ncss39"' "$report")" = 2

# Leave a successful report in place and break the next scan.
cp gradle/quality/fixtures/forbidden-invalid.txt gradle/quality/forbidden-clock.txt
: > summary.md
if ./gradlew --offline -PreadabilityPilot=all diagnostics > failure.log 2>&1; then
    echo 'Expected a scanner failure' >&2
    exit 1
fi
grep -F 'methodMissingFromJdk25' failure.log
test ! -s summary.md
if grep -F '### Static diagnostics' failure.log; then exit 1; fi
