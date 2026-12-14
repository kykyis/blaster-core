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


def run(root, *command):
    env = os.environ.copy()
    env.pop('BLASTER_DIAGNOSTICS_OUTCOME', None)
    env.pop('GITHUB_STEP_SUMMARY', None)
    result = subprocess.run(command, cwd=root, env=env, encoding='utf-8', capture_output=True, timeout=180)
    if result.returncode:
        raise AssertionError(f'{command} failed:\n{result.stdout[-3000:]}\n{result.stderr[-3000:]}')
    return result.stdout


def gradle(root, *args):
    return run(root, str(root / WRAPPER), '--offline', '--console=plain', *args)


def check_summary(root, incomplete=()):
    output = run(root, sys.executable, '.github/scripts/summarize-diagnostics.py')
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


def core_classpaths(root):
    prefix = 'Diagnostic classpaths: '
    output = gradle(root, '-q', 'diagnosticClasspaths')
    payload, = [line[len(prefix):] for line in output.splitlines() if line.startswith(prefix)]
    data = json.loads(payload)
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


if __name__ == '__main__':
    main()
