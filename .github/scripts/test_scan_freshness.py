"""Exercise the shipped diagnostic summary in an isolated copy of the checkout."""

import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory


ROOT = Path(__file__).resolve().parents[2]
WRAPPER = 'gradlew.bat' if os.name == 'nt' else 'gradlew'
TOOLS = ('SpotBugs', 'Forbidden APIs')
REPORTS = ('spotBugsReport', 'forbiddenApisReport')


def run(root, *command, expected=0, failed_step=False):
    env = os.environ.copy()
    env.pop('BLASTER_DIAGNOSTICS_OUTCOME', None)
    env.pop('GITHUB_STEP_SUMMARY', None)
    env.pop('BLASTER_DIAGNOSTIC_QUERY', None)
    if failed_step:
        env['BLASTER_DIAGNOSTICS_OUTCOME'] = 'failure'
    result = subprocess.run(command, cwd=root, env=env, encoding='utf-8', capture_output=True, timeout=180)
    if result.returncode != expected:
        raise AssertionError(f'{command} failed:\n{result.stdout[-3000:]}\n{result.stderr[-3000:]}')
    return result.stdout if expected == 0 else result.stdout + result.stderr


def gradle(root, *args, expected=0):
    return run(root, str(root / WRAPPER), '--offline', '--console=plain', *args, expected=expected)


def check_summary(root, incomplete=(), failed_step=False):
    output = run(root, sys.executable, '.github/scripts/summarize-diagnostics.py', failed_step=failed_step)
    if failed_step:
        assert 'diagnostic step failed' in output, output
    for tool in TOOLS:
        sections = [section for section in re.split(r'(?m)^- ', output) if section.startswith(f'**{tool} /')]
        assert len(sections) == 3, output
        for section in sections:
            if tool in incomplete:
                assert '· incomplete ·' in section, section
                assert not re.search(r'\b(?:existing|new|resolved)\b', section), section
            elif tool == 'SpotBugs' or '/ resource**' in section:
                assert ' findings' in section and ' resolved' in section, section
            else:
                # The current clock and executor scopes have known coverage gaps.
                assert 'coverage issues' in section or ' resolved' in section, section


def scan_inputs(root):
    prefix = 'Diagnostic classpaths: '
    output = gradle(root, '-q', 'diagnosticClasspaths')
    payload, = [line[len(prefix):] for line in output.splitlines() if line.startswith(prefix)]
    return json.loads(payload)


def core_classpaths(root):
    data = scan_inputs(root)
    return [data[name]['classpath'] for name in ('blaster-core.xml', 'forbiddenResourceScan.txt')]


def probe_classpaths(root):
    initial = core_classpaths(root)
    build_file = root / 'blaster-core/build.gradle'
    original = build_file.read_text(encoding='utf-8')
    build_file.write_text(original + "\ndependencies { compileOnly project(':blaster-http-api') }\n",
                          encoding='utf-8')
    dependencies = gradle(root, ':blaster-core:dependencies', '--configuration', 'compileClasspath')
    assert ':blaster-http-api' in dependencies, dependencies
    for before, after in zip(initial, core_classpaths(root)):
        assert set(before) < set(after) and all(Path(path).exists() for path in before), after
    check_summary(root, TOOLS)
    print('Added dependency invalidated both tools without removing old files.')

    build_file.write_text(original, encoding='utf-8')
    check_summary(root)
    build_file.write_text(original + """
sourceSets.main.compileClasspath = files(sourceSets.main.compileClasspath.files.toList().reverse())
""", encoding='utf-8')
    for before, after in zip(initial, core_classpaths(root)):
        assert sorted(before) == sorted(after) and before != after, (before, after)
    check_summary(root, TOOLS)
    print('Reordering alone invalidated both tools.')
    build_file.write_text(original, encoding='utf-8')


def probe_class_roots(root):
    module = root / 'blaster-data-jdbc'
    output = module / 'build/review-output'
    source = root / 'ReviewControl.java'
    source.write_text("""package review;

public class ReviewControl {
    public int broken() {
        Object value = null;
        return value.hashCode();
    }
}
""", encoding='utf-8')
    javac = Path(os.environ['JAVA_HOME']) / 'bin' / ('javac.exe' if os.name == 'nt' else 'javac')
    run(root, str(javac), '-d', str(output), str(source))

    report = 'blaster-data-jdbc.xml'
    before = scan_inputs(root)[report]['classes']
    with (module / 'build.gradle').open('a', encoding='utf-8') as build:
        build.write("\nsourceSets.main.output.classesDirs.from(layout.buildDirectory.dir('review-output'))\n")
    after = scan_inputs(root)[report]['classes']
    assert after == [*before, str(output.resolve())], (before, after)
    check_summary(root, ('SpotBugs',))

    gradle(root, 'spotBugsReport')
    summary = run(root, sys.executable, '.github/scripts/summarize-diagnostics.py')
    assert 'New <code>NP_ALWAYS_NULL</code> at <code>review/ReviewControl.java:' in summary, summary
    print('An added JDBC output invalidated SpotBugs and the rescan detected NP_ALWAYS_NULL.')


def probe_missing_init(root):
    missing = root / 'missing-init.gradle'
    assert not missing.exists()
    failure = gradle(root, '--init-script', str(missing), *REPORTS, expected=1)
    assert missing.name in failure and 'does not exist' in failure, failure
    check_summary(root, TOOLS)
    check_summary(root, TOOLS, failed_step=True)
    gradle(root, 'help')
    check_summary(root, TOOLS)
    print('Failure before settings rejected earlier comparisons with and without a step outcome.')


def probe_abbreviated_tasks(root):
    abbreviated = ('spotBRep', 'forbiddenApisRep')
    failure = gradle(root, '-PreadabilityPilot=invalid', *abbreviated, expected=1)
    assert 'readabilityPilot must be' in failure, failure
    check_summary(root, TOOLS)
    check_summary(root, TOOLS, failed_step=True)

    plan = gradle(root, '--dry-run', *abbreviated)
    for task in REPORTS:
        assert f':{task} SKIPPED' in plan.splitlines(), plan
    check_summary(root, TOOLS)
    gradle(root, *abbreviated)
    check_summary(root)
    print('Abbreviated task failure invalidated both tools until a successful rescan.')


def probe_attempts(root):
    gradle(root, *REPORTS)
    check_summary(root)
    probe_abbreviated_tasks(root)
    probe_missing_init(root)

    gradle(root, 'forbiddenApisReport')
    check_summary(root, ('SpotBugs',))
    print('Rescanning one tool restored only its own results.')

    # Start the direct-task probe with both tools freshly completed.
    gradle(root, *REPORTS)
    check_summary(root)
    failure = gradle(root, '-PreadabilityPilot=invalid', 'spotBugsBlasterDataJdbc',
                     'forbiddenResourceScan', expected=1)
    assert 'readabilityPilot must be' in failure, failure
    check_summary(root, TOOLS, failed_step=True)
    check_summary(root, TOOLS)
    print('Direct task configuration failure invalidated both previous completions.')

    gradle(root, *REPORTS)
    check_summary(root)
    failure = gradle(root, '-PreadabilityPilot=invalid', *REPORTS, expected=1)
    assert 'readabilityPilot must be' in failure, failure
    check_summary(root, TOOLS, failed_step=True)
    check_summary(root, TOOLS)
    print('Configuration failure invalidated both previous completions.')

    failure = gradle(root, '--continue', 'readabilityReport', *REPORTS, '-x', 'spotBugsBlasterCore', expected=1)
    assert 'Incomplete spotbugs scan' in failure, failure
    check_summary(root, ('SpotBugs',), failed_step=True)
    check_summary(root, ('SpotBugs',), failed_step=True)
    check_summary(root, ('SpotBugs',))
    print('Partial failure preserved Forbidden APIs across repeated summaries.')

    failure = gradle(root, '--continue', *REPORTS, '-x', 'forbiddenClockScan', expected=1)
    assert 'Incomplete forbidden-apis scan' in failure, failure
    check_summary(root, ('Forbidden APIs',))
    check_summary(root, ('Forbidden APIs',), failed_step=True)
    print('Reverse partial failure preserved SpotBugs.')
    probe_missing_init(root)


def main():
    tracked = run(ROOT, 'git', 'ls-files', '-z').split('\0')[:-1]
    with TemporaryDirectory() as temporary:
        root = Path(temporary)
        for name in tracked:
            target = root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / name, target, follow_symlinks=False)

        gradle(root, *REPORTS)
        check_summary(root)
        probe_classpaths(root)
        probe_class_roots(root)
        probe_attempts(root)


if __name__ == '__main__':
    main()
