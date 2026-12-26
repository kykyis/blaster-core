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

# The producer must reject redirection before deleting or writing any lists.
mkdir -p build/reports/readability sibling
printf 'unchanged\n' > sibling/production.txt
ln -s "$checkout/sibling" "$inventory"
if ./gradlew --offline readabilityInputs > producer.log 2>&1; then
    echo 'Expected rejection of a redirected inventory' >&2
    exit 1
fi
grep -F 'Unsafe diagnostic path' producer.log
grep -Fx 'unchanged' sibling/production.txt
test "$(find sibling -type f | wc -l)" -eq 1
unlink "$inventory"

scan readabilityFixtureReport
python3 .github/scripts/probe-readability.py --pilot all
check_inventory
grep -F 'PMD / tooling**' summary.md | grep -F 'baseline missing'
for scope in clock executor; do
    grep -Fx -- "- **Forbidden APIs / $scope** · 0 findings" summary.md > /dev/null
done
grep -F 'SpotBugs / blaster-core** · 0 findings' summary.md
cp summary.md first.md
scan
diff -u first.md summary.md

: > "$inventory/tooling.txt"
if check_inventory > /dev/null; then
    echo 'Missed a PMD inventory omission' >&2
    exit 1
fi

# Changing a fixture expires its exact approval even if all keys survive.
cp "$fixture" saved.java.txt
echo '// fixture edit' >> "$fixture"
if ./gradlew --offline diagnostics > failure.log 2>&1; then
    echo 'Expected fixture approval to expire' >&2
    exit 1
fi
grep -F 'Fixture changed' failure.log
mv saved.java.txt "$fixture"

# Add an unassigned source and then cross the threshold without a clean.
extra=.github/scripts/ToolingProbe.java
sed 's/NcssFixture/ToolingProbe/g' "$fixture" > "$extra"
echo "$extra" >> expected.txt
sort -o expected.txt expected.txt
scan
check_inventory
report=build/reports/readability/cognitive-20-tooling.xml
grep -F "file name=\"$extra\"" "$report"
if grep -q 'rule="NcssCount".*method="ncss39"' "$report"; then exit 1; fi
sed '/int ncss39()/,/return value;/s/return value;/value++; return value;/' "$extra" > changed.txt
mv changed.txt "$extra"
scan
test "$(grep -c 'rule="NcssCount".*method="ncss39"' "$report")" = 1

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
