"""Regression fixtures for the diagnostic baseline comparison."""

import hashlib
import importlib.util
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

from diagnostic_pmd import IncompleteReport, ReportError, pmd, sha256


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
        checkout = TemporaryDirectory()
        self.addCleanup(checkout.cleanup)
        cwd = Path.cwd()
        self.addCleanup(os.chdir, cwd)
        os.chdir(checkout.name)
        env = patch.dict(os.environ, {'BLASTER_DIAGNOSTICS_OUTCOME': 'success'})
        self.addCleanup(env.stop)
        env.start()
        self.write(QUALITY / 'pmd.xml', '<ruleset/>')
        self.write(INVENTORY, f'{SOURCE}\n')
        self.current_inputs = {'production': frozenset({SOURCE.as_posix()})}
        live_inventory = patch.object(summary, 'current_pmd_inputs', return_value=self.current_inputs)
        self.addCleanup(live_inventory.stop)
        live_inventory.start()
        self.classpaths = {}
        live_classpaths = patch.object(summary, 'current_classpaths', return_value=self.classpaths)
        self.addCleanup(live_classpaths.stop)
        live_classpaths.start()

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
        content = hashlib.sha256(SOURCE.as_posix().encode() + b'\0' + hashlib.sha256(SOURCE.read_bytes()).digest())
        self.write(METADATA, json.dumps({
            'schemaVersion': 1, 'scope': scope, 'version': '7.30.0', 'rules': {RULE: CONFIG},
            'reportSha256': sha256(REPORT), 'sourcesSha256': sha256(INVENTORY),
            'sourceRulesetSha256': sha256(QUALITY / 'pmd.xml'),
            'sourceContentSha256': content.hexdigest(),
        }))

    def test_pmd_overloads_repeated_keys_and_line_shift(self):
        self.make_report()
        _, original, ambiguous = pmd(REPORT, current_inputs=self.current_inputs)
        self.assertFalse(ambiguous)
        keys = [key for key, _ in original]
        self.assertEqual(keys[0], keys[1])
        self.assertNotEqual(keys[0], keys[2])
        self.assertIn('示例', keys[0][3])
        self.make_report(offset=4)
        _, shifted, ambiguous = pmd(REPORT, current_inputs=self.current_inputs)
        self.assertFalse(ambiguous)
        self.assertEqual(keys, [key for key, _ in shifted])
        self.assertNotEqual(original[0][1], shifted[0][1])

    def test_wrong_scope_and_stale_sources_are_incomplete(self):
        self.make_report(scope='tests')
        with self.assertRaisesRegex(IncompleteReport, 'Expected scope production'):
            pmd(REPORT, current_inputs=self.current_inputs)
        self.make_report()
        self.write(SOURCE, SOURCE.read_text(encoding='utf-8') + '\n')
        with self.assertRaisesRegex(IncompleteReport, 'source content changed'):
            pmd(REPORT, current_inputs=self.current_inputs)

    def test_baseline_remains_immutable_on_errors_and_missing_sources(self):
        self.write(BASELINE, json.dumps({
            'schemaVersion': 2, 'sha': 'historical', 'scopes': {
                'PMD': {'production': {'version': '7.30.0', 'rules': {RULE: CONFIG},
                                       'findings': [[RULE, ':blaster-core', str(SOURCE), 'old', 'run()']]}},
            },
        }))
        before = BASELINE.read_bytes()
        errors = [('<broken', 'error'),
                  (f'<pmd xmlns="{XML_NS}"><error/></pmd>', 'error'),
                  (None, 'incomplete')]
        for content, status in errors:
            with self.subTest(content=content):
                if content is None:
                    REPORT.unlink()
                else:
                    self.write(REPORT, content)
                rendered = '\n'.join(summary.summarize())
                self.assertIn(f'PMD / production** · {status}', rendered)
                self.assertNotIn('resolved', rendered)
                self.assertEqual(BASELINE.read_bytes(), before)

    def test_unavailable_live_inventory_is_incomplete(self):
        self.make_report()
        self.write(BASELINE, json.dumps({'schemaVersion': 2, 'sha': 'historical', 'scopes': {}}))
        with patch.object(summary, 'current_pmd_inputs', side_effect=IncompleteReport('Inventory unavailable')):
            rendered = '\n'.join(summary.summarize())
        self.assertIn('PMD / production** · incomplete · Inventory unavailable', rendered)
        self.assertNotIn('resolved', rendered)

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

    def complete_scan(self, paths, version, groups):
        metadata = {}
        for name, path in groups.items():
            if path.is_dir():
                files = {str(f.relative_to(path)): sha256(f) for f in path.rglob('*') if f.is_file()}
                metadata[name] = [{'path': str(path), 'files': files}]
            else:
                metadata[name] = [{'path': str(path), 'sha256': sha256(path)}]
        reports = {path.name: {'inputs': metadata, 'runtime': '25.0.4', 'parameters': {'scope': path.name},
                               'sha256': sha256(path)} for path in paths}
        for path in paths:
            self.classpaths[path.name] = {key: [str(groups[key])] for key in ('classes', 'classpath', 'tool')}
        marker = paths[0].parent / 'completed.json'
        manifest = marker.with_name('inputs.json')
        attempts = Path('.gradle/blaster-diagnostics')
        self.write(attempts / marker.parent.name, 'current')
        self.write(attempts / 'latest', 'current')
        self.write(manifest, json.dumps({'schema': 2, 'attempt': 'current', 'checkout': str(Path.cwd()),
                                         'version': version, 'reports': reports}))
        self.write(marker, json.dumps({'sha256': sha256(manifest)}))
        return marker

    def assert_stale(self, tool, paths):
        for path in paths:
            with self.subTest(path=path):
                original = path.read_bytes()
                for change in ('replace', 'remove'):
                    if change == 'replace':
                        path.write_bytes(original + b'changed')
                    else:
                        path.unlink()
                    sections = [section for section in '\n'.join(summary.summarize()).split('\n- ')
                                if section.startswith(f'**{tool} /')]
                    self.assertEqual(len(sections), 3)
                    for section in sections:
                        self.assertIn('incomplete', section)
                        self.assertNotIn('resolved', section)
                    path.write_bytes(original)

    def test_spotbugs_requires_an_intact_completed_set(self):
        self.write(BASELINE, json.dumps({'schemaVersion': 2, 'sha': 'old', 'scopes': {'SpotBugs': {
            'blaster-core': {'findings': [['NP_ALWAYS_NULL', 'Old', 'run']]}}}}))
        paths = []
        for module in ('blaster-core', 'blaster-data-jdbc', 'blaster-http-netty'):
            path = Path('build/reports/spotbugs') / f'{module}.xml'
            self.write(path, f'<BugCollection version="4.10.3"><Project><Jar>/{module}/build/</Jar></Project>'
                       '<Errors errors="0" missingClasses="0"/><FindBugsSummary total_classes="1" total_bugs="0"/>'
                       '</BugCollection>')
            paths.append(path)
        groups = {key: Path(key) for key in ('jdk', 'tool', 'configuration', 'classpath', 'auxiliary')}
        groups['filter'] = QUALITY / 'spotbugs-include.xml'
        for path in groups.values():
            self.write(path, 'original')
        bytecode = Path('classes/A.class')
        self.write(bytecode, 'original')
        marker = self.complete_scan(paths, '4.10.3', dict(groups, classes=bytecode.parent))
        self.assertIn('1 resolved', '\n'.join(summary.summarize()))
        for paths_by_report in ({}, dict(self.classpaths[paths[0].name], tool=['other.jar']),
                                dict(self.classpaths[paths[0].name], classes=['classes', 'added'])):
            with patch.dict(self.classpaths, {paths[0].name: paths_by_report}):
                rendered = '\n'.join(summary.summarize())
                self.assertEqual(rendered.count('**SpotBugs /'), 3)
                self.assertNotIn('resolved', rendered)
                self.assertNotIn('0 findings', rendered)
        self.assert_stale('SpotBugs', [*paths, marker, marker.with_name('inputs.json'), bytecode, *groups.values()])
        self.write(Path('classes/B.class'), 'added')
        self.assertNotIn('1 resolved', '\n'.join(summary.summarize()))

    def test_partial_diagnostic_failure_keeps_completed_scopes(self):
        self.write(BASELINE, json.dumps({'schemaVersion': 2, 'sha': 'historical', 'scopes': {}}))
        self.write(QUALITY / 'forbidden-resource.txt', 'java.lang.Thread#start()\n')
        reports = Path('build/reports/forbidden-apis')
        header = 'Forbidden APIs 3.11\nClass patterns: Core\n'
        self.write(reports / 'forbiddenClockScan.txt', header + 'Exit: none\nStatus: ERROR\n')
        self.write(reports / 'forbiddenExecutorScan.txt', header + 'Exit: 0\nStatus: INCOMPLETE\n'
                   + ''.join(f'Delegation outside scope: A -> B{i}\n' for i in range(8)))
        self.write(reports / 'forbiddenResourceScan.txt', header + 'Exit: 1\nStatus: FINDINGS\n'
                   'Ownership review: A (A.java:2) calls java.lang.Thread#start()\n'
                   'Reading API signatures: forbidden-resource.txt\n'
                   'ERROR: Forbidden method invocation: java.lang.Thread#start()\n'
                   'ERROR:   in A (A.java:2)\n'
                   'Scanned 1 class file(s) for forbidden API invocations (in 0.1s), 1 error(s).\n')
        groups = {name: Path(name) for name in ('jdk', 'tool', 'configuration', 'classpath', 'inventory')}
        groups['signatures'] = QUALITY / 'forbidden-resource.txt'
        for path in groups.values():
            if not path.exists():
                self.write(path, 'original')
        bytecode = Path('classes/A.class')
        staged = Path('staged/A.class')
        for path in (bytecode, staged):
            self.write(path, 'original')
        paths = list(reports.glob('*.txt'))
        marker = self.complete_scan(paths, '3.11', dict(groups, classes=bytecode.parent, staged=staged.parent))
        self.assert_stale('Forbidden APIs', [*paths, marker, marker.with_name('inputs.json'), bytecode, staged, *groups.values()])
        with patch.dict(os.environ, {'BLASTER_DIAGNOSTICS_OUTCOME': 'failure'}):
            rendered = '\n'.join(summary.summarize())
        self.assertIn('diagnostic step failed', rendered)
        self.assertIn('clock** · error', rendered)
        self.assertIn('executor** · incomplete · 8 coverage issues', rendered)
        self.assertEqual(rendered.count('Delegation outside scope: A -&gt;'), summary.HINT_LIMIT)
        self.assertNotIn('0 findings', rendered)
        self.assertIn('resource** · 1 findings · baseline missing', rendered)
        self.assertIn('Ownership review · 1', rendered)
        latest = Path('.gradle/blaster-diagnostics/latest')
        latest.unlink()
        for outcome in ('', 'failure'):
            with self.subTest(outcome=outcome), patch.dict(os.environ, {'BLASTER_DIAGNOSTICS_OUTCOME': outcome}):
                stale = '\n'.join(summary.summarize())
                self.assertEqual(stale.count('Gradle initialization was not confirmed'), 3)
                self.assertNotIn('1 findings', stale)
        with patch.dict(os.environ, {'BLASTER_DIAGNOSTICS_OUTCOME': 'failure'}):
            self.write(latest, 'next')
            stale = '\n'.join(summary.summarize())
            self.assertEqual(stale.count('Scan belongs to an earlier diagnostic attempt'), 3)
            self.assertNotIn('1 findings', stale)
        with patch.dict(os.environ, {'BLASTER_DIAGNOSTICS_OUTCOME': 'skipped'}):
            self.assertNotIn('resource', '\n'.join(summary.summarize()))

    def test_parsers_validate_text_and_xml_totals(self):
        self.write(QUALITY / 'forbidden-clock.txt', 'java.lang.System#currentTimeMillis()\n')
        text_report = Path('clock.txt')
        good = ('Forbidden APIs 3.11\nClass patterns: Core\nExit: 1\n'
                'Reading API signatures: forbidden-clock.txt\n'
                'ERROR: Forbidden method invocation: java.lang.System#currentTimeMillis()\n'
                'ERROR:   in io.blaster.示例 (示例.java:2)\n'
                'Scanned 1 class file(s) for forbidden API invocations (in 0.1s), 1 error(s).\n')
        self.write(text_report, good)
        self.assertEqual(summary.forbidden(text_report, 'clock')[1][0][1], '示例.java:2')
        self.write(text_report, good.replace('Exit: 1\n', 'Exit: 1\nStatus: FINDINGS\n'))
        self.assertEqual(len(summary.forbidden(text_report, 'clock')[1]), 1)
        self.write(text_report, good.replace('Exit: 1\n', 'Exit: 1\nStatus: INCOMPLETE\n'))
        with self.assertRaises(IncompleteReport):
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
        with self.assertRaises(IncompleteReport):
            summary.spotbugs(xml_report, 'blaster-data-jdbc')


if __name__ == '__main__':
    unittest.main()
