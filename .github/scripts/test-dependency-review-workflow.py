#!/usr/bin/env python3
"""Exercise the dependency review workflow without network access or GitHub Actions."""

import base64
import contextlib
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import textwrap
import unittest
import urllib.error
import urllib.request
from unittest.mock import patch

DEFAULT_WORKFLOW = Path(__file__).resolve().parent.parent / 'workflows' / 'dependency-review.yml'
WORKFLOW = Path(sys.argv.pop(1)) if len(sys.argv) > 1 and not sys.argv[1].startswith('-') else DEFAULT_WORKFLOW
BASE = 'a' * 40
HEAD = 'b' * 40


def load_script():
    workflow = WORKFLOW.read_text(encoding='utf-8')
    script = workflow.split("          python3 - <<'PY'\n", 1)[1].rsplit('\n          PY', 1)[0]
    return compile(textwrap.dedent(script), str(WORKFLOW), 'exec')


class Response:
    def __init__(self, value, headers=None):
        self.data = json.dumps(value).encode('utf-8')
        self.headers = headers or {}

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def read(self, size):
        return self.data[:size]


class Opener:
    def __init__(self, graph_pages, comparison):
        self.graph_pages = iter(graph_pages)
        self.comparison = comparison
        self.calls = []

    def open(self, request, timeout):
        if request.get_method() != 'GET':
            raise AssertionError('Only GET requests are permitted')
        self.calls.append(request.full_url)
        if '/dependency-graph/compare/' in request.full_url:
            page = next(self.graph_pages)
            if isinstance(page, Exception):
                raise page
            return Response(*page)
        if '/compare/' not in request.full_url:
            raise AssertionError('Unexpected API endpoint')
        if isinstance(self.comparison, Exception):
            raise self.comparison
        return Response(self.comparison)


class DependencyReviewTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.script = load_script()

    def run_workflow(self, graph_pages, comparison=None):
        opener = Opener(graph_pages, comparison if comparison is not None else {'files': []})
        with tempfile.NamedTemporaryFile() as output:
            env = {'BASE_SHA': BASE, 'HEAD_SHA': HEAD, 'GH_TOKEN': 'test-token',
                   'REPOSITORY': 'owner/repo', 'GITHUB_STEP_SUMMARY': output.name}
            log = io.StringIO()
            with patch.dict(os.environ, env), patch.object(urllib.request, 'build_opener', return_value=opener), contextlib.redirect_stdout(log):
                exec(self.script, {})
            summary = Path(output.name).read_text(encoding='utf-8')
        self.assertLessEqual(len(summary.encode('utf-8')), 128 * 1024)
        self.assertIn(BASE, summary)
        self.assertIn(HEAD, summary)
        lines = log.getvalue().splitlines()
        self.assertTrue(lines[0].startswith('::stop-commands::'))
        marker = lines[0].removeprefix('::stop-commands::')
        self.assertEqual(len(marker), 32)
        self.assertEqual(lines[-1], '::' + marker + '::')
        self.assertTrue(all('/snapshots' not in call for call in opener.calls))
        return summary, opener.calls

    @staticmethod
    def item(**overrides):
        value = {'change_type': 'added', 'manifest': 'build.gradle', 'ecosystem': 'maven',
                 'name': 'org.yaml:snakeyaml', 'version': '2.7',
                 'vulnerabilities': [{'severity': 'high', 'advisory_ghsa_id': 'GHSA-test',
                                      'advisory_summary': '<script>alert(1)</script>'}]}
        value.update(overrides)
        return value

    def test_graph_vulnerability_and_escaping(self):
        summary, calls = self.run_workflow([([self.item()], {})])
        self.assertIn('GHSA-test', summary)
        self.assertIn('INTRODUCED VULNERABILITY', summary)
        self.assertIn('&lt;script&gt;', summary)
        self.assertNotIn('INCOMPLETE', summary)
        self.assertEqual(len(calls), 2)

    def test_missing_head_and_gradle_fallback(self):
        diff = "@@ -1 +1 @@\n-    implementation 'org.yaml:snakeyaml:2.4'\n+    implementation 'org.yaml:snakeyaml:2.7'"
        warning = base64.b64encode(b'No head snapshot').decode('ascii')
        comparison = {'files': [{'filename': 'blaster-config/build.gradle', 'patch': diff}]}
        summary, calls = self.run_workflow([([], {'x-github-dependency-graph-snapshot-warnings': warning})], comparison)
        for expected in ('INCOMPLETE', 'No head snapshot', 'org.yaml:snakeyaml:2.4', 'org.yaml:snakeyaml:2.7', 'DECLARED (unverified)'):
            self.assertIn(expected, summary)
        self.assertEqual(len(calls), 2)

    def test_large_response_has_bounded_summary(self):
        entries = [self.item(name='dependency-' + str(i) + 'x' * 250) for i in range(5000)]
        self.assertGreater(len(json.dumps(entries).encode()), 1024 * 1024)
        summary, calls = self.run_workflow([(entries, {})])
        self.assertIn('INCOMPLETE', summary)
        self.assertNotIn('Omitted rows: 0', summary)
        self.assertEqual(len(calls), 2)

    def test_api_error(self):
        error = urllib.error.HTTPError('https://api.github.com', 403, 'Forbidden', {}, None)
        summary, calls = self.run_workflow([error])
        self.assertIn('INCOMPLETE', summary)
        self.assertIn('API or schema failure: HTTP 403', summary)
        self.assertEqual(len(calls), 2)

    def test_removed_vulnerability_and_single_line_fields(self):
        item = self.item(change_type='removed', name='old\n::error::not-a-command')
        summary, _ = self.run_workflow([([item], {})])
        self.assertIn('OTHER GRAPH VULNERABILITY (not an introduced finding)', summary)
        self.assertIn('old ::error::not-a-command', summary)
        self.assertNotIn('INTRODUCED VULNERABILITY', summary)

    def test_unrelated_pom_graph_does_not_hide_gradle_declarations(self):
        diff = "@@ -1 +1 @@\n-    implementation 'org.yaml:snakeyaml:2.4'\n+    implementation 'org.yaml:snakeyaml:2.7'"
        comparison = {'files': [{'filename': 'blaster-config/build.gradle', 'patch': diff}]}
        pom = self.item(manifest='pom.xml', name='other:dependency', version='1.0', vulnerabilities=[])
        summary, calls = self.run_workflow([([pom], {})], comparison)
        for expected in ('INCOMPLETE', 'DECLARED (unverified)', 'org.yaml:snakeyaml:2.4',
                         'org.yaml:snakeyaml:2.7', 'Returned graph only: 1 introduced graph entries checked; 0 advisories'):
            self.assertIn(expected, summary)
        self.assertEqual(len(calls), 2)

    def test_complete_gradle_graph_matches_across_manifests(self):
        diff = "@@ -1 +1 @@\n-    implementation 'org.yaml:snakeyaml:2.4'\n+    implementation 'org.yaml:snakeyaml:2.7'"
        comparison = {'files': [{'filename': 'blaster-config/build.gradle', 'patch': diff,
                                 'additions': 1, 'deletions': 1}]}
        removed = self.item(manifest='settings.gradle', change_type='removed', version='2.4', vulnerabilities=[])
        added = self.item(manifest='settings.gradle', version='2.7', vulnerabilities=[])
        summary, _ = self.run_workflow([([removed, added], {})], comparison)
        self.assertNotIn('INCOMPLETE', summary)
        self.assertNotIn('DECLARED (unverified)', summary)
        self.assertIn('Returned graph only: 1 introduced graph entries checked; 0 advisories', summary)
        summary, _ = self.run_workflow([([added], {})], comparison)
        self.assertIn('INCOMPLETE', summary)
        self.assertIn('org.yaml:snakeyaml:2.4', summary)
        self.assertNotIn('DECLARED (unverified) blaster-config/build.gradle | added', summary)

    def test_dynamic_gradle_declarations_with_unrelated_maven_graph(self):
        pom = self.item(manifest='pom.xml', name='other:dependency', vulnerabilities=[])
        for filename in ('build.gradle', 'settings.gradle.kts'):
            with self.subTest(filename=filename):
                comparison = {'files': [{'filename': filename,
                                         'patch': '@@ -1 +1 @@\n-implementation(oldDependency)\n+implementation(newDependency)'}]}
                summary, _ = self.run_workflow([([pom], {})], comparison)
                self.assertIn('INCOMPLETE', summary)
                self.assertIn('dynamic declarations cannot be verified', summary)

    def test_patch_content_starting_with_diff_markers_is_counted(self):
        comparison = {'files': [{'filename': 'settings.gradle', 'patch': '@@ -1 +1 @@\n---old\n+++new',
                                 'additions': 1, 'deletions': 1}]}
        summary, _ = self.run_workflow([([self.item(manifest='settings.gradle')], {})], comparison)
        self.assertNotIn('INCOMPLETE', summary)

    def test_comparison_failure_missing_and_truncated_patches(self):
        graph = [([self.item()], {})]
        error = urllib.error.HTTPError('https://api.github.com', 403, 'Forbidden', {}, None)
        summary, _ = self.run_workflow(graph, error)
        self.assertIn('Commit comparison failed: HTTP 403', summary)
        summary, _ = self.run_workflow(graph, {'files': [{'filename': 'build.gradle'}]})
        self.assertIn('no available patch', summary)
        summary, _ = self.run_workflow(graph, {'files': [{'filename': 'build.gradle', 'patch': '@@ -1 +1 @@',
                                                           'additions': 1, 'deletions': 1}]})
        self.assertIn('patch may be truncated', summary)
        self.assertIn('INCOMPLETE', summary)

    def test_pagination_and_reject_unsafe_link(self):
        path = 'https://api.github.com/repos/owner/repo/dependency-graph/compare/' + BASE + '...' + HEAD
        headers = {'Link': '<' + path + '?page=2>; rel="next"'}
        summary, calls = self.run_workflow([([self.item(name='first')], headers), ([self.item(name='second')], {})])
        self.assertIn('first', summary)
        self.assertIn('second', summary)
        self.assertEqual(len(calls), 3)
        unsafe = {'Link': '<https://evil.example/steal>; rel="next"'}
        summary, calls = self.run_workflow([([self.item()], unsafe)])
        self.assertIn('INCOMPLETE', summary)
        self.assertIn('API or schema failure', summary)
        self.assertEqual(len(calls), 2)  # The second request is the safe commit fallback.
        self.assertTrue(all('evil.example' not in call for call in calls))


if __name__ == '__main__':
    unittest.main()
