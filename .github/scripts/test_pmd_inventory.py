"""Check PMD coverage against an independent checkout inventory."""

import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
SCOPES = ('production', 'tests', 'standalone', 'starter', 'tooling')
INVENTORY_DIRECTORY = Path('build/reports/readability/inputs')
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
        inventory = checkout / TOOLING_INVENTORY
        inventory.write_text('', encoding='utf-8')
        try:
            assert_complete_inventory(checkout, tracked)
        except AssertionError as error:
            assert 'missing=' in str(error), error
        else:
            raise AssertionError('Undetected tooling omission')

        (checkout / TOOLING_SOURCE).write_text(TOOLING_PROBE, encoding='utf-8')
        run(checkout, str(wrapper), '--offline', '-PreadabilityPilot=all', 'readabilityToolingReport')
        assert_complete_inventory(checkout, tracked + [TOOLING_SOURCE.as_posix()])
        xml = ET.parse(checkout / TOOLING_REPORT)
        added = [finding.attrib['rule'] for entry in xml.findall('{*}file')
                 if Path(entry.attrib['name']) == TOOLING_SOURCE
                 for finding in entry.findall('{*}violation')]
        assert 'NcssCount' in added, added

        print('Verified all five PMD scopes, omitted inputs and new tooling findings.')


if __name__ == '__main__':
    main()
