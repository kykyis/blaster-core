#!/usr/bin/env bash
# Exercise the mandatory decision without changing the caller's sources or reports.
set -euo pipefail
checkout=$(mktemp -d)
trap 'rm -rf -- "$checkout"' EXIT
git ls-files -z | tar -cf - --null -T - | tar -xf - -C "$checkout"
cd "$checkout"
export GITHUB_STEP_SUMMARY="$checkout/summary.md"

reject() {
    local task=$1
    shift
    if ./gradlew --offline checkSpotBugs "$@" > probe.log 2>&1 || ! grep -F "> Task :$task FAILED" probe.log; then
        tail -40 probe.log
        exit 1
    fi
}

modules=(blaster-core blaster-http-netty blaster-data-jdbc)
for module in "${modules[@]}"; do
    cat > "$module/src/main/java/SpotProbe.java" <<'JAVA'
final class SpotProbe {
    int length() {
        String value = null;
        return value.length();
    }
}
JAVA
done
reject checkSpotBugs
for module in "${modules[@]}"; do
    grep -F "$module (" summary.md | grep -F 'Unapproved NP_ALWAYS_NULL'
    rm "$module/src/main/java/SpotProbe.java"
done
./gradlew --offline checkSpotBugs
reject checkSpotBugs -x spotBugsBlasterCore
grep -F 'SKIPPED spotBugsBlasterCore' probe.log
reject checkSpotBugs -x :blaster-data-jdbc:compileDiagnosticJava
grep -F 'SKIPPED :blaster-data-jdbc:compileDiagnosticJava' probe.log
filter=gradle/quality/spotbugs-include.xml
cp "$filter" original.xml
echo '<FindBugsFilter/>' > "$filter"
reject checkSpotBugs
grep -F 'Unreviewed SpotBugs configuration' probe.log
echo "<broken" > "$filter"
reject checkSpotBugs
grep -F "SpotBugs reported analysis errors" probe.log
mv original.xml "$filter"
cp build.gradle original.gradle
cat >> build.gradle <<'GRADLE'
tasks.named('spotBugsBlasterCore') {
    mainClass = 'missing.SpotBugsLauncher'
}
GRADLE
reject spotBugsBlasterCore
grep -F 'SpotBugs failed for :blaster-core' probe.log
mv original.gradle build.gradle
./gradlew --offline checkSpotBugs
