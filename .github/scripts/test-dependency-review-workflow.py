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

    def run_workflow(self, graph_pages, comparison=None, submission='not requested for PR'):
        opener = Opener(graph_pages, comparison if comparison is not None else {'files': []})
        with tempfile.NamedTemporaryFile() as output:
            env = {'SUBMISSION': submission, 'BASE_SHA': BASE, 'HEAD_SHA': HEAD, 'GH_TOKEN': 'test-token',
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

    def test_unrelated_changes_do_not_require_maven_diff(self):
        for name, items in [('README.md', []), ('.github/workflows/core.yml', [self.item(ecosystem='actions')])]:
            summary, _ = self.run_workflow([(items, {})], {'files': [{'filename': name}]})
            self.assertNotIn('INCOMPLETE', summary)
            self.assertIn('no tracked Gradle inputs changed', summary)
            self.assertIn('does not establish full snapshot coverage', summary)

    def test_incomplete_inputs_or_failed_submission(self):
        for comparison in ({'files': [], 'total_files': 1},
                           {'files': [{'filename': 'gradle/libs.versions.toml'}]},
                           {'files': [{'filename': 'new.txt', 'previous_filename': 'build.gradle'}]}):
            summary, _ = self.run_workflow([([], {})], comparison)
            self.assertIn('INCOMPLETE', summary)
            self.assertNotIn('no tracked Gradle inputs changed', summary)
        summary, _ = self.run_workflow([([], {})], submission='failure')
        self.assertIn('INCOMPLETE', summary)
        self.assertIn('Submission: failure', summary)

    def test_same_coordinate_in_two_modules_requires_both_manifests(self):
        files = [{'filename': module + '/build.gradle', 'patch': "+implementation 'org.yaml:snakeyaml:2.7'"}
                 for module in ('one', 'two')]
        summary, _ = self.run_workflow([([self.item(manifest='one/build.gradle')], {})], {'files': files})
        self.assertIn('DECLARED (unverified) two/build.gradle', summary)
        self.assertNotIn('DECLARED (unverified) one/build.gradle', summary)

    def test_graph_vulnerability_and_escaping(self):
        summary, calls = self.run_workflow([([self.item()], {})])
        self.assertIn('GHSA-test', summary)
        self.assertIn('INTRODUCED VULNERABILITY', summary)
        self.assertIn('&lt;script&gt;', summary)
        self.assertNotIn('INCOMPLETE', summary)
        self.assertEqual(len(calls), 2)

    def test_unknown_license_is_diagnostic(self):
        for fields in ({}, {'license': None}, {'license': ''}, {'license': '  '}):
            with self.subTest(fields=fields):
                summary, _ = self.run_workflow([([self.item(**fields)], {})])
                self.assertIn(' | License: unknown\n', summary)
                self.assertNotIn('INCOMPLETE', summary)

    def test_partial_graph_preserves_escaped_license_and_advisory(self):
        item = self.item(license='MIT\n</pre> & "test"')
        summary, _ = self.run_workflow([([item, {}], {})])
        self.assertIn('INCOMPLETE', summary)
        self.assertIn('API or schema failure', summary)
        self.assertIn('License: MIT &lt;/pre&gt; &amp; &quot;test&quot;', summary)
        self.assertIn('GHSA-test', summary)

    def test_malformed_and_truncated_licenses(self):
        items = [self.item(license=[]), self.item(license='&' * 1100)]
        summary, _ = self.run_workflow([(items, {})])
        self.assertIn('INCOMPLETE', summary)
        self.assertIn('Unexpected Maven license format', summary)
        self.assertIn('License: unknown', summary)
        self.assertIn('truncated fields: 1', summary)

    def test_push_review_condition_allows_failed_submission(self):
        workflow = DEFAULT_WORKFLOW.with_name('dependency-submission.yml').read_text(encoding='utf-8')
        review = workflow.split('  review-dependency-changes:\n', 1)[1]
        self.assertIn('    needs: submit-dependency-graph\n', review)
        self.assertIn("    if: ${{ !cancelled() && needs.submit-dependency-graph.result != 'skipped' }}\n", review)
        self.assertIn('    uses: ./.github/workflows/dependency-review.yml\n', review)

    def test_missing_head_and_gradle_fallback(self):
        diff = "@@ -1 +1 @@\n-    implementation 'org.yaml:snakeyaml:2.4'\n+    implementation 'org.yaml:snakeyaml:2.7'"
        warning = base64.b64encode(b'No head snapshot').decode('ascii')
        comparison = {'files': [{'filename': 'blaster-config/build.gradle', 'patch': diff}]}
        summary, calls = self.run_workflow([([], {'x-github-dependency-graph-snapshot-warnings': warning})], comparison)
        for expected in ('INCOMPLETE', 'No head snapshot', 'org.yaml:snakeyaml:2.4', 'org.yaml:snakeyaml:2.7', 'DECLARED (unverified)'):
            self.assertIn(expected, summary)
        self.assertEqual(len(calls), 2)

    def test_large_response_has_bounded_summary(self):
        entries = [self.item(name='dependency-' + str(i) + 'x' * 250, license='MIT & ISC') for i in range(5000)]
        self.assertGreater(len(json.dumps(entries).encode()), 1024 * 1024)
        summary, calls = self.run_workflow([(entries, {})])
        self.assertIn('INCOMPLETE', summary)
        self.assertNotIn('Omitted rows: 0', summary)
        shown = summary.count('GRAPH added') + summary.count('INTRODUCED VULNERABILITY')
        self.assertIn(f'Omitted rows: {2 * len(entries) - shown};', summary)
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

    def test_aggregate_manifest_cannot_confirm_module_changes(self):
        diff = "@@ -1 +1 @@\n-    implementation 'org.yaml:snakeyaml:2.4'\n+    implementation 'org.yaml:snakeyaml:2.7'"
        comparison = {'files': [{'filename': 'blaster-config/build.gradle', 'patch': diff,
                                 'additions': 1, 'deletions': 1}]}
        removed = self.item(manifest='settings.gradle', change_type='removed', version='2.4', license='MIT', vulnerabilities=[])
        added = self.item(manifest='settings.gradle', version='2.7', license='Apache-2.0', vulnerabilities=[])
        summary, _ = self.run_workflow([([removed, added], {})], comparison)
        self.assertEqual([line for line in summary.splitlines() if line.startswith('GRAPH ')], [
            'GRAPH removed | settings.gradle | maven | org.yaml:snakeyaml | 2.4 | unknown | License: MIT',
            'GRAPH added | settings.gradle | maven | org.yaml:snakeyaml | 2.7 | unknown | License: Apache-2.0',
        ])
        self.assertIn('INCOMPLETE', summary)
        self.assertIn('graph may aggregate modules', summary)
        self.assertIn('DECLARED (unverified) blaster-config/build.gradle | removed', summary)
        self.assertIn('DECLARED (unverified) blaster-config/build.gradle | added', summary)
        self.assertIn('Returned graph only: 1 introduced graph entries checked; 0 advisories', summary)

    def test_missing_netty_bom_with_matched_snakeyaml(self):
        diff = ("@@ -1 +1 @@\n+implementation 'org.yaml:snakeyaml:2.7'\n"
                "+implementation platform('io.netty:netty-bom:4.1.118.Final')")
        comparison = {'files': [{'filename': 'blaster-http-netty/build.gradle', 'patch': diff}]}
        summary, _ = self.run_workflow([([self.item(manifest='blaster-http-netty/build.gradle', vulnerabilities=[])], {})], comparison)
        self.assertIn('INCOMPLETE', summary)
        self.assertIn('DECLARED (unverified) blaster-http-netty/build.gradle | added | io.netty:netty-bom:4.1.118.Final', summary)
        self.assertNotIn('DECLARED (unverified) blaster-http-netty/build.gradle | added | org.yaml', summary)

    def test_supported_literal_forms_fully_reconciled(self):
        forms = ["implementation 'org.yaml:snakeyaml:2.7'",
                 'implementation "org.yaml:snakeyaml:2.7"',
                 'implementation("org.yaml:snakeyaml:2.7")',
                 "implementation('org.yaml:snakeyaml:2.7')",
                 "implementation platform('org.yaml:snakeyaml:2.7')",
                 'implementation platform("org.yaml:snakeyaml:2.7")',
                 'implementation(platform("org.yaml:snakeyaml:2.7"))',
                 "implementation(enforcedPlatform('org.yaml:snakeyaml:2.7'))",
                 'implementation enforcedPlatform("org.yaml:snakeyaml:2.7")',
                 "implementation 'org.yaml:snakeyaml:2.7'; // explanation",
                 'implementation(platform("org.yaml:snakeyaml:2.7")); // explanation']
        for form in forms:
            with self.subTest(form=form):
                comparison = {'files': [{'filename': 'build.gradle.kts', 'patch': '@@ -0,0 +1 @@\n+' + form}]}
                summary, _ = self.run_workflow([([self.item(manifest='build.gradle.kts', vulnerabilities=[])], {})], comparison)
                self.assertNotIn('INCOMPLETE', summary)
                self.assertNotIn('DECLARED (unverified)', summary)

    def test_wrapped_literal_requires_direction_coordinate_version_and_gradle_provenance(self):
        patch_text = "@@ -1 +1 @@\n-implementation platform('io.netty:netty-bom:4.1.1')\n+implementation(platform(\"io.netty:netty-bom:4.1.2\"))"
        comparison = {'files': [{'filename': 'build.gradle', 'patch': patch_text}]}
        removed = self.item(change_type='removed', name='io.netty:netty-bom', version='4.1.1', vulnerabilities=[])
        added = self.item(name='io.netty:netty-bom', version='4.1.2', vulnerabilities=[])
        summary, _ = self.run_workflow([([removed, added], {})], comparison)
        self.assertNotIn('INCOMPLETE', summary)
        for mismatched in (dict(removed, change_type='added'), dict(removed, name='io.netty:other'),
                           dict(removed, version='4.1.0'), dict(removed, manifest='pom.xml')):
            with self.subTest(mismatched=mismatched):
                summary, _ = self.run_workflow([([mismatched, added], {})], comparison)
                self.assertIn('INCOMPLETE', summary)
                self.assertIn('removed | io.netty:netty-bom:4.1.1', summary)

    def test_unverified_gradle_edits_with_existing_graph_rows(self):
        statements = ['implementation(libs.netty)',
                      'mavenCentral()',
                      'withSourcesJar( )',
                      "implementation('org.yaml:snakeyaml:2.7' + suffix)",
                      'implementation("org.yaml:snakeyaml:2.7${suffix}")',
                      "implementation 'org.yaml:snakeyaml:2.7' suffix",
                      "/* implementation 'org.yaml:snakeyaml:2.7' */"]
        for statement in statements:
            with self.subTest(statement=statement):
                patch_text = "@@ -0,0 +1,2 @@\n+implementation 'org.yaml:snakeyaml:2.7'\n+" + statement
                comparison = {'files': [{'filename': 'build.gradle', 'patch': patch_text}]}
                summary, _ = self.run_workflow([([self.item(vulnerabilities=[])], {})], comparison)
                self.assertIn('INCOMPLETE', summary)
                self.assertIn('outside supported literal declarations', summary)
                self.assertNotIn('DECLARED (unverified)', summary)

    def test_blank_and_comment_edits_are_ignored(self):
        patch_text = "@@ -0,0 +1,3 @@\n+implementation 'org.yaml:snakeyaml:2.7'\n+  // implementation 'missing:artifact:1'\n+   "
        comparison = {'files': [{'filename': 'build.gradle', 'patch': patch_text}]}
        summary, _ = self.run_workflow([([self.item(vulnerabilities=[])], {})], comparison)
        self.assertNotIn('INCOMPLETE', summary)
        self.assertNotIn('missing:artifact', summary)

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
        self.assertIn('outside supported literal declarations', summary)
        self.assertNotIn('patch may be truncated', summary)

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
