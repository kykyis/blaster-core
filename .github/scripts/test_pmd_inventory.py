"""Exercise the Job Summary against a source added after a real PMD scan."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
REPORT = Path('build/reports/readability/cognitive-20.xml')
INVENTORY = REPORT.parent / 'inputs/production.txt'
SOURCE = Path('blaster-core/src/main/java/io/blaster/core/InventoryFreshnessProbe.java')
PROBE = '''package io.blaster.core;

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


def run(root, *command):
    env = os.environ.copy()
    env.pop('BLASTER_DIAGNOSTICS_OUTCOME', None)
    env.pop('GITHUB_STEP_SUMMARY', None)
    result = subprocess.run(command, cwd=root, env=env, encoding='utf-8', capture_output=True)
    if result.returncode:
        raise AssertionError(f'{command} failed:\n{result.stdout[-3000:]}\n{result.stderr[-3000:]}')
    return result.stdout


def production_summary(root):
    output = run(root, sys.executable, '.github/scripts/summarize-diagnostics.py')
    for section in re.split(r'(?m)^- ', output):
        if section.startswith('**PMD / production**'):
            return section
    raise AssertionError(f'No production PMD summary:\n{output}')


def new_cognitive_findings(section):
    match = re.search(r'<code>CognitiveComplexity</code> · \d+ existing · (\d+) new · \d+ resolved', section)
    if match is None:
        raise AssertionError(f'No Cognitive Complexity comparison:\n{section}')
    return int(match[1])


def main():
    tracked = run(ROOT, 'git', 'ls-files', '-z').split('\0')[:-1]
    with TemporaryDirectory() as temporary:
        checkout = Path(temporary)
        for name in tracked:
            target = checkout / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / name, target, follow_symlinks=False)

        wrapper = checkout / ('gradlew.bat' if os.name == 'nt' else 'gradlew')
        scan = (str(wrapper), '--offline', '--console=plain', 'readabilityReport')
        run(checkout, *scan)
        before = new_cognitive_findings(production_summary(checkout))
        scanned = (checkout / INVENTORY).read_bytes()

        (checkout / SOURCE).write_text(PROBE, encoding='utf-8')
        stale = production_summary(checkout)
        assert '· incomplete · Java inputs changed after the PMD scan (1 added, 0 removed)' in stale, stale
        assert not re.search(r'\b(?:existing|new|resolved)\b', stale), stale
        assert (checkout / INVENTORY).read_bytes() == scanned

        run(checkout, *scan)
        refreshed = production_summary(checkout)
        assert new_cognitive_findings(refreshed) == before + 1, refreshed
        xml = ET.parse(checkout / REPORT)
        added = [finding.attrib['rule'] for source in xml.findall('{*}file')
                 if Path(source.attrib['name']).name == SOURCE.name
                 for finding in source.findall('{*}violation')]
        assert sorted(added) == ['CognitiveComplexity', 'NcssCount'], added
        print(stale.strip())
        print(refreshed.strip())


if __name__ == '__main__':
    main()
