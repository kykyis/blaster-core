"""Exercise the Job Summary against Java added or omitted after a real PMD scan."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
SCOPES = ('production', 'tests', 'standalone', 'starter', 'tooling')
INVENTORY_DIRECTORY = Path('build/reports/readability/inputs')
PRODUCTION_REPORT = Path('build/reports/readability/cognitive-20.xml')
PRODUCTION_INVENTORY = PRODUCTION_REPORT.parent / 'inputs/production.txt'
PRODUCTION_SOURCE = Path('blaster-core/src/main/java/io/blaster/core/InventoryFreshnessProbe.java')
PRODUCTION_PROBE = '''package io.blaster.core;

final class InventoryFreshnessProbe {
    int score(boolean enabled) {
        int count = 0;
''' + '''        if (enabled) {
            count++;
        }
''' * 20 + '''        return count;
    }
}
'''
TOOLING_REPORT = Path('build/reports/readability/cognitive-20-tooling.xml')
TOOLING_INVENTORY = TOOLING_REPORT.parent / 'inputs/tooling.txt'
TOOLING_SOURCE = Path('.github/scripts/ToolingInventoryProbe.java')
TOOLING_PROBE = '''final class ToolingInventoryProbe {
    int score() {
        int count = 0;
''' + '''        count++;
''' * 42 + '''        return count;
    }
}
'''


def run(root, *command):
    env = os.environ.copy()
    env.pop('BLASTER_DIAGNOSTICS_OUTCOME', None)
    env.pop('GITHUB_STEP_SUMMARY', None)
    result = subprocess.run(command, cwd=root, env=env, encoding='utf-8', capture_output=True)
    if result.returncode:
        raise AssertionError(f'{command} failed:\n{result.stdout[-3000:]}\n{result.stderr[-3000:]}')
    return result.stdout


def scope_summary(root, scope):
    output = run(root, sys.executable, '.github/scripts/summarize-diagnostics.py')
    for section in re.split(r'(?m)^- ', output):
        if section.startswith(f'**PMD / {scope}**'):
            return section
    raise AssertionError(f'No {scope} PMD summary:\n{output}')


def new_cognitive_findings(section):
    match = re.search(r'<code>CognitiveComplexity</code> · \d+ existing · (\d+) new · \d+ resolved', section)
    if match is None:
        raise AssertionError(f'No Cognitive Complexity comparison:\n{section}')
    return int(match[1])


def assert_complete_inventory(checkout, tracked):
    expected = {Path(path).as_posix() for path in tracked if path.endswith('.java')}
    entries = [path for scope in SCOPES
               for path in (checkout / INVENTORY_DIRECTORY / f'{scope}.txt').read_text(encoding='utf-8').splitlines()]
    actual = set(entries)
    assert len(entries) == len(actual), 'Duplicate Java PMD inputs'
    assert actual == expected, (
        f'Java PMD inventory mismatch: {len(expected - actual)} missing, {len(actual - expected)} unexpected; '
        f'missing={sorted(expected - actual)}, unexpected={sorted(actual - expected)}'
    )


def main():
    tracked = run(ROOT, 'git', 'ls-files', '-z').split('\0')[:-1]
    with TemporaryDirectory() as temporary:
        checkout = Path(temporary)
        for name in tracked:
            target = checkout / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / name, target, follow_symlinks=False)

        wrapper = checkout / ('gradlew.bat' if os.name == 'nt' else 'gradlew')
        scan_all = (str(wrapper), '--offline', '--console=plain', '-PreadabilityPilot=all',
                    'readabilityCalibration', 'readabilityFixtureReport')
        run(checkout, *scan_all)
        assert_complete_inventory(checkout, tracked)
        run(checkout, sys.executable, '.github/scripts/probe-readability.py', '--pilot', 'all')
        before = new_cognitive_findings(scope_summary(checkout, 'production'))
        assert '· incomplete ·' not in scope_summary(checkout, 'tooling')

        production_inventory = (checkout / PRODUCTION_INVENTORY).read_bytes()
        source = checkout / PRODUCTION_SOURCE
        source.write_text(PRODUCTION_PROBE, encoding='utf-8')
        stale = scope_summary(checkout, 'production')
        assert '· incomplete · Java inputs changed after the PMD scan (1 added, 0 removed)' in stale, stale
        assert not re.search(r'\b(?:existing|new|resolved)\b', stale), stale
        assert (checkout / PRODUCTION_INVENTORY).read_bytes() == production_inventory

        run(checkout, str(wrapper), '--offline', '--console=plain', 'readabilityReport')
        refreshed = scope_summary(checkout, 'production')
        assert new_cognitive_findings(refreshed) == before + 1, refreshed
        xml = ET.parse(checkout / PRODUCTION_REPORT)
        added = [finding.attrib['rule'] for entry in xml.findall('{*}file')
                 if Path(entry.attrib['name']).name == source.name
                 for finding in entry.findall('{*}violation')]
        assert sorted(added) == ['CognitiveComplexity', 'NcssCount'], added

        tooling_inventory = (checkout / TOOLING_INVENTORY).read_bytes()
        tooling_source = checkout / TOOLING_SOURCE
        tooling_source.write_text(TOOLING_PROBE, encoding='utf-8')
        stale = scope_summary(checkout, 'tooling')
        assert '· incomplete · Java inputs changed after the PMD scan (1 added, 0 removed)' in stale, stale
        assert not re.search(r'\b(?:existing|new|resolved)\b', stale), stale
        assert (checkout / TOOLING_INVENTORY).read_bytes() == tooling_inventory

        run(checkout, *scan_all)
        refreshed = scope_summary(checkout, 'tooling')
        assert '· incomplete ·' not in refreshed, refreshed
        xml = ET.parse(checkout / TOOLING_REPORT)
        added = [finding.attrib['rule'] for entry in xml.findall('{*}file')
                 if Path(entry.attrib['name']) == TOOLING_SOURCE
                 for finding in entry.findall('{*}violation')]
        assert 'NcssCount' in added, added

        contents = tooling_source.read_bytes()
        tooling_source.unlink()
        omitted = scope_summary(checkout, 'tooling')
        assert '· incomplete · Java inputs changed after the PMD scan (0 added, 1 removed)' in omitted, omitted
        tooling_source.write_bytes(contents)
        assert '· incomplete ·' not in scope_summary(checkout, 'tooling')
        print(stale.strip())
        print(refreshed.strip())
        print(omitted.strip())


if __name__ == '__main__':
    main()
