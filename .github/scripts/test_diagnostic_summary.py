"""Regression fixtures for the diagnostic baseline comparison."""

import importlib.util
import json
import os
import shutil
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
import xml.etree.ElementTree as ET

from diagnostic_pmd import ReportError, pmd, sha256
from pmd_approvals import audit


spec = importlib.util.spec_from_file_location('summary', Path(__file__).with_name('summarize-diagnostics.py'))
summary = importlib.util.module_from_spec(spec)
spec.loader.exec_module(summary)

RULE = 'CognitiveComplexity'
CONFIG = {'definition': 'category/java/design.xml/CognitiveComplexity', 'properties': {'reportLevel': '20'}}
SOURCE = Path('blaster-core/src/main/java/io/blaster/示例.java')
REPORT = Path('build/reports/readability/cognitive-20.xml')
INVENTORY = REPORT.parent / 'inputs/production.txt'
METADATA = REPORT.with_suffix('.xml.json')
QUALITY = Path('gradle/quality')
BASELINE = QUALITY / 'diagnostic-baseline.json'
XML_NS = 'http://pmd.sourceforge.net/report/2.0.0'


class DiagnosticFixtures(unittest.TestCase):
    def setUp(self):
        checkout = TemporaryDirectory(prefix='diagnostic checkout ')
        self.addCleanup(checkout.cleanup)
        cwd = Path.cwd()
        self.addCleanup(os.chdir, cwd)
        os.chdir(checkout.name)
        self.root = Path.cwd()
        self.scripts = self.root / '.github/scripts'
        self.scripts.mkdir(parents=True)
        for name in ('summarize-diagnostics.py', 'diagnostic_pmd.py', 'pmd_approvals.py', 'DiagnosticIdentity.java'):
            shutil.copyfile(Path(summary.__file__).with_name(name), self.scripts / name)
        self.write(QUALITY / 'pmd.xml', '<ruleset/>')
        self.write(INVENTORY, f'{SOURCE}\n')

    def write(self, path, text):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding='utf-8')

    def make_report(self, offset=0, scope='production'):
        self.write(SOURCE, '\n' * offset + '''package io.blaster;

class 示例 {
    void run(String value) {}
    void run(int value) {}
}
''')
        root = ET.Element('pmd', {'xmlns': XML_NS, 'version': '7.30.0'})
        source = ET.SubElement(root, 'file', name=SOURCE.as_posix())
        for line in (4, 4, 5):
            item = ET.SubElement(source, 'violation', rule=RULE, beginline=str(line + offset), begincolumn='10')
            item.text = 'Localized finding without identity fields'
        REPORT.write_bytes(ET.tostring(root, encoding='utf-8'))
        self.write(METADATA, json.dumps({
            'schemaVersion': 1, 'scope': scope, 'version': '7.30.0', 'rules': {RULE: CONFIG},
            'reportSha256': sha256(REPORT),
            'sourceRulesetSha256': sha256(QUALITY / 'pmd.xml'),
        }))

    def cli(self, *args):
        return [sys.executable, str(self.scripts / 'summarize-diagnostics.py'), *args]

    def run_cli(self, *args, **kwargs):
        return subprocess.run(self.cli(*args), capture_output=True, encoding='utf-8', **kwargs)

    def test_rejects_old_and_invalid_arguments(self):
        for args in ((), ('--diagnostics',), ('--diagnostics', 'production'),
                     ('--diagnostics', 'invalid', '20'), ('--diagnostics', 'all', '21'),
                     ('--diagnostics', '20', 'production'), ('--review', 'extra'),
                     ('--check-pmd', 'extra'), ('--check-spotbugs', 'extra'),
                     ('--check-forbidden', 'extra'), ('--unknown',),
                     ('--diagnostics', 'production', '20', 'production'),
                     (str(INVENTORY.parent), '20', 'production'),
                     ('../fixture', '20', *summary.ALL_SCOPES, '--review'),
                     (str(self.root / 'build-other'), '20', *summary.ALL_SCOPES, '--check-pmd')):
            with self.subTest(args=args):
                result = self.run_cli(*args)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('Invalid diagnostic arguments', result.stderr)
                self.assertEqual(result.stdout, '')

    def complete_inventory(self):
        for scope in ('tests', 'starter', 'standalone', 'tooling'):
            self.write(INVENTORY.parent / f'{scope}.txt', '')
        self.write(QUALITY / 'pmd-approvals.json', json.dumps({'groups': []}))

    def test_rejects_working_directory_outside_checkout(self):
        other = self.root / 'other'
        other.mkdir()
        result = self.run_cli('--check-pmd', cwd=other)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Unsafe diagnostic path', result.stdout + result.stderr)

    def test_inventory_mismatch_does_not_disclose_paths(self):
        self.complete_inventory()
        secret = 'private-sensitive-source-name'
        self.write(INVENTORY, f'{secret}.java\n')
        for mode in ('--review', '--check-pmd'):
            output = self.root / 'summary.md'
            output.write_text('', encoding='utf-8')
            result = self.run_cli(mode, env=dict(os.environ, GITHUB_STEP_SUMMARY=str(output)))
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('PMD input mismatch', result.stdout + result.stderr)
            self.assertNotIn(secret, result.stdout + result.stderr + output.read_text(encoding='utf-8'))

    def test_rejects_symlink_paths_before_reading(self):
        self.check_unsafe_link('file')
        self.check_unsafe_link('directory')

    @unittest.skipUnless(os.name == 'nt', 'Windows junctions require Windows')
    def test_rejects_junction_before_reading(self):
        self.check_unsafe_link('junction')

    def check_unsafe_link(self, kind):
        self.complete_inventory()
        target = self.root / 'outside'
        target.mkdir(exist_ok=True)
        self.write(target / 'production.txt', 'private contents')
        link = self.root / 'build' / 'reports' / 'readability' / 'inputs'
        link.rename(self.root / f'original-{kind}')

        try:
            if kind == 'junction':
                subprocess.run(['cmd', '/c', 'mklink', '/J', str(link), str(target)], check=True)
            elif kind == 'directory':
                link.symlink_to(target, target_is_directory=True)
            else:
                link.mkdir()
                (link / 'production.txt').symlink_to(target / 'production.txt')
        except PermissionError as error:
            if os.name != 'nt' or kind == 'junction':
                raise
            self.skipTest(f'Cannot create {kind} link: {error}')
        hook = self.root / 'audit'
        hook.mkdir(exist_ok=True)
        self.write(hook / 'sitecustomize.py', """import os
import sys
target = os.path.realpath(os.environ['AUDIT_TARGET'])
fd = os.open(os.environ['AUDIT_MARKER'], os.O_WRONLY | os.O_CREAT, 0o600)
def audit(event, args):
    if event == 'open' and isinstance(args[0], (str, bytes)):
        path = os.path.realpath(os.fsdecode(args[0]))
        if path == target or path.startswith(target + os.sep):
            os.write(fd, b'read')
sys.addaudithook(audit)
""")
        marker = self.root / 'audit-marker'
        env = dict(os.environ, PYTHONPATH=str(hook), PYTHONDONTWRITEBYTECODE='1',
                   AUDIT_TARGET=str(target), AUDIT_MARKER=str(marker))
        output = self.root / 'summary.md'
        env['GITHUB_STEP_SUMMARY'] = str(output)
        try:
            subprocess.run([sys.executable, '-c', "open('build/reports/readability/inputs/production.txt').close()"],
                           env=env, check=True)
            self.assertEqual(marker.read_bytes(), b'read')
            marker.write_bytes(b'')
            for mode in ('--review', '--check-pmd'):
                output.write_bytes(b'')
                result = self.run_cli(mode, env=env)
                self.assertNotIn('private contents', result.stdout + result.stderr + output.read_text(encoding='utf-8'))
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('Unsafe diagnostic path', result.stdout + result.stderr)
                self.assertEqual(marker.read_bytes(), b'')
        finally:
            if kind == 'junction':
                os.rmdir(link)
            elif kind == 'directory':
                link.unlink()
            else:
                (link / 'production.txt').unlink()
                link.rmdir()

    def test_pmd_overloads_repeated_keys_and_line_shift(self):
        self.make_report()
        _, original, ambiguous = pmd(REPORT, 'production', INVENTORY)
        self.assertFalse(ambiguous)
        keys = [key for key, _ in original]
        self.assertEqual(keys[0], keys[1])
        self.assertNotEqual(keys[0], keys[2])
        self.assertIn('示例', keys[0][3])
        self.make_report(offset=4)
        _, shifted, ambiguous = pmd(REPORT, 'production', INVENTORY)
        self.assertFalse(ambiguous)
        self.assertEqual(keys, [key for key, _ in shifted])
        self.assertNotEqual(original[0][1], shifted[0][1])

    def test_wrong_scope_or_repeated_input_fails(self):
        self.make_report(scope='tests')
        with self.assertRaisesRegex(ReportError, 'Expected scope production'):
            pmd(REPORT, 'production', INVENTORY)
        self.make_report()
        self.write(INVENTORY, f'{SOURCE}\n{SOURCE}\n')
        with self.assertRaisesRegex(ReportError, 'repeated Java source'):
            pmd(REPORT, 'production', INVENTORY)

    def test_diff_and_limited_unicode_hints(self):
        def key(index):
            return (RULE, ':blaster-core', str(SOURCE), 'io.blaster.示例', f'run{index}()')

        accepted = {'version': '7.30.0', 'rules': {RULE: CONFIG}, 'findings': [key(0), key(0), key(8)]}
        findings = [(key(index), f'{SOURCE}:{index + 1}') for index in range(7)]
        current = {'version': '7.30.0', 'rules': {RULE: CONFIG}}
        lines = '\n'.join(summary.comparison('PMD', 'production', (current, findings, []), accepted))
        self.assertIn('1 existing · 6 new · 2 resolved', lines)
        self.assertEqual(lines.count('New <code>'), summary.HINT_LIMIT)
        self.assertIn('1 more locations', lines)
        self.assertIn('示例.java', lines)

        changes = {'version': '7.30.0', 'rules': {RULE: {'changed': True}}}
        lines = '\n'.join(summary.comparison('PMD', 'production', (changes, findings, []), accepted))
        self.assertIn('incompatible rule', lines)
        self.assertNotIn('resolved', lines)

        lines = '\n'.join(summary.comparison('PMD', 'production',
                                             (current, findings, [(RULE, str(SOURCE))]), accepted))
        self.assertIn('incomplete identity comparison', lines)
        self.assertNotIn('resolved', lines)

    def test_incompatible_snapshots_never_report_resolution(self):
        current = {'version': '7.30.0', 'scopeDefinition': 'main', 'sourceRulesetSha256': 'current',
                   'rules': {'ComplexLambdaBody': CONFIG}, 'pilotInputs': {'rule.java': 'current'}}
        for change in ({'scopeDefinition': 'other'}, {'sourceRulesetSha256': 'previous'},
                       {'pilotInputs': {'rule.java': 'previous'}}):
            with self.subTest(change=change):
                accepted = dict(current, findings=[['ComplexLambdaBody', 'old']], **change)
                lines = '\n'.join(summary.comparison('PMD', 'production', (current, [], []), accepted))
                self.assertIn('incompatible', lines)
                self.assertNotIn('resolved', lines)

        previous = {'version': '3.11', 'status': 'INCOMPLETE'}
        lines = '\n'.join(summary.comparison('Forbidden APIs', 'clock', ({'version': '3.11'}, [], []), previous))
        self.assertIn('incomplete baseline coverage', lines)
        self.assertNotIn('resolved', lines)

    def test_clean_report_cannot_override_a_changed_filter(self):
        config = {'SpotBugs': {'version': '4.10.3', 'configuration': 'reviewed'}}
        self.write(QUALITY / 'bytecode-review.json', json.dumps(config))
        with self.assertRaisesRegex(ReportError, 'Unreviewed SpotBugs configuration'):
            summary.verify_configuration('SpotBugs', 'blaster-core',
                                         {'version': '4.10.3', 'configuration': 'weaker'})

    def test_approval_is_local_and_requires_one_match(self):
        site = {'rule': RULE, 'type': 'Example', 'symbol': 'work()'}
        group = {'scope': 'production', 'path': str(SOURCE), 'module': ':blaster-core',
                 'owner': 'Core', 'reason': 'Fixture', 'expiresOn': 'Body change', 'sites': [site]}
        config = {'version': '7', 'sourceRulesetSha256': 'abc', 'pilotInputs': {}, 'groups': [group]}
        metadata = dict(config, rulesetSha256='abc')
        key = (RULE, ':blaster-core', str(SOURCE), 'Example', 'work()')
        match = (key, 'line 1')
        moved = ((*key[:-1], 'moved()'), 'line 1')
        self.assertEqual(audit(config, 'production', (metadata, [match, moved], [])), (1, 1))
        self.assertEqual(audit(config, 'tests', (metadata, [match], [])), (0, 1))
        with self.assertRaisesRegex(ReportError, 'Unapproved CognitiveComplexity'):
            audit(config, 'production', (metadata, [match, moved], []), require_clean=True)
        with self.assertRaisesRegex(ReportError, 'Ambiguous'):
            audit(config, 'production', (metadata, [match], [(RULE, 'line 1')]), require_clean=True)
        for findings in ([], [moved], [match, match]):
            with self.assertRaisesRegex(ReportError, 'exactly one'):
                audit(config, 'production', (metadata, findings, []))
        with self.assertRaisesRegex(ReportError, 'thresholds'):
            audit(config, 'production', (dict(metadata, rulesetSha256='changed'), [match], []))
        with self.assertRaisesRegex(ReportError, 'change to pilotInputs'):
            audit(config, 'production', (dict(metadata, pilotInputs={'rule': 'changed'}), [match], []))
        group['expiresAt'] = '2000-01-01'
        with self.assertRaisesRegex(ReportError, 'Expired PMD approval'):
            audit(config, 'production', (metadata, [match], []))
        del group['expiresAt']
        group['sites'].append(site)
        with self.assertRaisesRegex(ReportError, 'Duplicate'):
            audit(config, 'production', (metadata, [match], []))

    def test_publish_only_after_all_required_reports_are_valid(self):
        self.make_report()
        self.write(BASELINE, json.dumps({'schemaVersion': 2, 'sha': 'historical', 'scopes': {}}))
        before = BASELINE.read_bytes()
        self.write(QUALITY / 'spotbugs-include.xml', '<FindBugsFilter/>')
        for module in ('blaster-core', 'blaster-http-netty', 'blaster-data-jdbc'):
            self.write(Path(f'build/reports/spotbugs/{module}.xml'), f"""<BugCollection version="4.10.3">
                <Project><Jar>/checkout/{module}/build/classes/java/main</Jar></Project>
                <Errors errors="0" missingClasses="0"/>
                <FindBugsSummary total_classes="1" total_bugs="0"/>
            </BugCollection>""")
        self.write(QUALITY / 'forbidden-resource.txt', 'java.lang.Thread#start()\n')
        reports = Path('build/reports/forbidden-apis')
        for scope in ('clock', 'executor', 'resource'):
            status = 'CLEAN' if scope == 'resource' else 'INCOMPLETE\nDelegation outside scope: A -> B'
            report = reports / f'forbidden{scope.capitalize()}Scan.txt'
            self.write(report, f'Forbidden APIs 3.11\nClass patterns: Core\nExit: 0\nStatus: {status}\n'
                       'Expected classes: 1\nActual input classes: 1\nExpected: A\nActual: A\n'
                       f'Reading API signatures: forbidden-{scope}.txt\n'
                       'Scanned 1 class file(s) for forbidden API invocations (in 0.1s), 0 error(s).\n')

        output = Path('summary.md')
        command = self.cli('--diagnostics', 'production', '20')
        env = dict(os.environ, GITHUB_STEP_SUMMARY=str(output))
        self.write(REPORT.parent / 'cognitive-20-tests.xml', '<ignored')
        result = subprocess.run(command, env=env, capture_output=True, encoding='utf-8')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('clock** · incomplete', result.stdout)
        self.assertIn('resource** · 0 findings · baseline missing', result.stdout)
        self.assertNotIn('PMD / tests', result.stdout)
        self.assertEqual(output.read_text().strip(), result.stdout.strip())

        for level in ('15', '25'):
            result = self.run_cli('--diagnostics', 'none', level, env=env)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertNotIn('PMD /', result.stdout)
            self.assertIn('SpotBugs / blaster-core', result.stdout)
            self.assertIn('Forbidden APIs / clock', result.stdout)

        resource = reports / 'forbiddenResourceScan.txt'
        for content in (None, 'broken'):
            with self.subTest(content=content):
                if content is None:
                    resource.unlink()
                else:
                    self.write(resource, content)
                self.write(output, '')
                result = subprocess.run(command, env=env, capture_output=True, encoding='utf-8')
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('Forbidden APIs / resource', result.stderr)
                self.assertEqual(result.stdout, '')
                self.assertEqual(output.read_text(), '')
                self.assertEqual(BASELINE.read_bytes(), before)

    def test_parsers_validate_text_and_xml_totals(self):
        self.write(QUALITY / 'forbidden-clock.txt', 'java.lang.System#currentTimeMillis()\n')
        text_report = Path('clock.txt')
        good = ('Forbidden APIs 3.11\nClass patterns: Core\nExit: 1\nStatus: FINDINGS\n'
                'Expected classes: 1\nActual input classes: 1\nExpected: io.blaster.示例\nActual: io.blaster.示例\n'
                'Reading API signatures: forbidden-clock.txt\n'
                'ERROR: Forbidden method invocation: java.lang.System#currentTimeMillis()\n'
                'ERROR:   in io.blaster.示例 (示例.java:2)\n'
                'Scanned 1 class file(s) for forbidden API invocations (in 0.1s), 1 error(s).\n')
        self.write(text_report, good)
        self.assertEqual(summary.forbidden(text_report, 'clock')[1][0][1], '示例.java:2')
        for record in ('Actual: io.blaster.示例', 'Expected: io.blaster.示例', 'Actual input classes: 1'):
            self.write(text_report, good.replace(record, ''))
            with self.assertRaises(ReportError):
                summary.forbidden(text_report, 'clock')
        self.write(text_report, good.replace('FINDINGS', 'INCOMPLETE\nMissing class: B'))
        with self.assertRaises(summary.CoverageGap):
            summary.forbidden(text_report, 'clock')
        self.write(text_report, 'Forbidden APIs 3.11\nClass patterns: Core\nExit: none\nStatus: ERROR\n')
        with self.assertRaises(ReportError):
            summary.forbidden(text_report, 'clock')
        self.write(text_report, good.replace('1 error(s)', '2 error(s)'))
        with self.assertRaises(ReportError):
            summary.forbidden(text_report, 'clock')

        self.write(QUALITY / 'spotbugs-include.xml', '<FindBugsFilter/>')
        xml_report = Path('spotbugs.xml')
        self.write(xml_report, '''<BugCollection version="4.10.3">
            <Project><Jar>/checkout/blaster-core/build/classes/java/main</Jar></Project>
            <Errors errors="0" missingClasses="0"/>
            <FindBugsSummary total_classes="1" total_bugs="0"/>
        </BugCollection>''')
        self.assertEqual(summary.spotbugs(xml_report, 'blaster-core')[1], [])
        with self.assertRaises(ReportError):
            summary.spotbugs(xml_report, 'blaster-data-jdbc')


if __name__ == '__main__':
    unittest.main()
