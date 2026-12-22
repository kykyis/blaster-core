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
    if grep -E '^> Task :([^ ]*:)?compile(Java|TestJava)( |$)' review.log; then
        echo 'Review scheduled a standard Java compiler' >&2
        exit 1
    fi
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

# Each production module has its own diagnostic compiler. Review must leave
# standard compilation and its output untouched.
while IFS='=' read -r module _; do
    grep -E "^> Task ${module}:compileDiagnosticJava( |$)" review.log
done < architecture-tests/project-dependencies.properties

cat > verify-standard-compilers.gradle <<'GRADLE'
gradle.projectsEvaluated {
    gradle.rootProject.subprojects.findAll { it.plugins.hasPlugin('java') }.each { project ->
        ['compileJava', 'compileTestJava'].each { name ->
            def compiler = project.tasks.named(name).get()
            def receipt = project.layout.buildDirectory.file("diagnostic-review/${name}.json").get().asFile
            if (compiler.inputs.properties.containsKey('reviewSourceDigest') ||
                    compiler.outputs.files.files.contains(receipt) || receipt.exists()) {
                throw new GradleException("Standard compiler has review state: ${compiler.path}")
            }
        }
    }
}
GRADLE
standard_compile() {
    ./gradlew --offline -I verify-standard-compilers.gradle :blaster-core:compileJava > standard.log 2>&1 ||
        { tail -35 standard.log; exit 1; }
}
standard_class=blaster-core/build/classes/java/main/io/blaster/core/internal/time/NanoClock.class
diagnostic_class=blaster-core/build/diagnostics/classes/io/blaster/core/internal/time/NanoClock.class
standard_compile
test -s "$standard_class"
test -s "$diagnostic_class"
python3 - "$standard_class" > standard-class.json <<'PYTHON'
import hashlib
import json
from pathlib import Path
import sys

path = Path(sys.argv[1])
print(json.dumps([path.stat().st_mtime_ns, hashlib.sha256(path.read_bytes()).hexdigest()]))
PYTHON
accept
standard_compile
grep -Fx '> Task :blaster-core:compileJava UP-TO-DATE' standard.log
python3 - "$standard_class" <<'PYTHON'
import hashlib
import json
from pathlib import Path
import sys

path = Path(sys.argv[1])
actual = [path.stat().st_mtime_ns, hashlib.sha256(path.read_bytes()).hexdigest()]
assert actual == json.loads(Path('standard-class.json').read_text()), 'Review changed standard classes'
PYTHON

# The scanners must see exactly the bytecode produced by the regular build.
./gradlew --offline compileJava :architecture-tests:compileTestJava > parity.log 2>&1 ||
    { tail -35 parity.log; exit 1; }
python3 - <<'PYTHON'
from pathlib import Path

def bytecode(directory):
    return {p.relative_to(directory): p.read_bytes() for p in directory.rglob('*.class')}

projects = Path('architecture-tests/project-dependencies.properties').read_text().splitlines()
modules = [line.split('=', 1)[0].lstrip(':').replace(':', '/') for line in projects]
for module in modules + ['architecture-tests']:
    build = Path(module) / 'build'
    scope = 'test' if module == 'architecture-tests' else 'main'
    regular = bytecode(build / 'classes/java' / scope)
    diagnostic = bytecode(build / 'diagnostics/classes')
    assert regular and regular == diagnostic, f'Diagnostic bytecode differs in {module}'
print(f'Validated bytecode for {len(modules) + 1} source sets')
PYTHON

# A same-size, same-timestamp class substitution must invalidate the receipt.
cp -p "$diagnostic_class" saved-class.bin
python3 - "$diagnostic_class" <<'PYTHON'
import os
from pathlib import Path
import sys

path = Path(sys.argv[1])
before = path.stat()
content = bytearray(path.read_bytes())
assert content[:4] == b'\xca\xfe\xba\xbe' and len(content) > 4
assert content.count(b'NanoClock.java') == 1
content = content.replace(b'NanoClock.java', b'FakeClock.java')
path.write_bytes(content)
os.utime(path, ns=(before.st_atime_ns, before.st_mtime_ns))
assert path.stat().st_size == before.st_size and path.stat().st_mtime_ns == before.st_mtime_ns
PYTHON
reject 'Stale :blaster-core:compileDiagnosticJava output'
accept --rerun-tasks
grep -Fx '> Task :blaster-core:compileDiagnosticJava' review.log
cmp saved-class.bin "$diagnostic_class"
rm saved-class.bin
reject 'SKIPPED :blaster-core:compileDiagnosticJava' -x :blaster-core:compileDiagnosticJava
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
reject 'SKIPPED :blaster-core:compileDiagnosticJava' -x :blaster-core:compileDiagnosticJava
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
