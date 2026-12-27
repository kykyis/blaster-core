"""Regression fixtures for the Core workflow outputs."""

import contextlib
import io
import json
import os
from pathlib import Path
import runpy
import subprocess
import tempfile
import textwrap
import unittest
from unittest.mock import patch

import core_result as core


verify = runpy.run_path(str(Path(__file__).with_name('verify-core.py')))['verify']
SHA = 'a' * 40


class CoreResults(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.output = Path(directory.name) / 'outputs'
        environment = patch.dict(os.environ, {
            'GITHUB_SHA': SHA, 'GITHUB_RUN_ID': '123', 'GITHUB_RUN_ATTEMPT': '2',
            'GITHUB_OUTPUT': str(self.output), 'RUNNER_OS': 'Linux', 'RUNNER_ARCH': 'X64',
            'BLASTER_RECORD_CORE': 'true', 'GITHUB_REPOSITORY': 'owner/project',
            'GITHUB_SERVER_URL': 'https://github.com', 'CHECKOUT': 'success', 'JAVA': 'success',
            'DEPENDENCIES': 'success', 'VERIFY': 'success', 'FIXTURES': 'success', 'LINT': 'success',
        }, clear=True)
        environment.start()
        self.addCleanup(environment.stop)

    def test_platform_outputs(self):
        for platform, mode in core.PROFILES.items():
            os.environ['RUNNER_OS'] = platform
            core.record_verification(mode, SHA)
            os.environ['VERIFIED'] = self.output.read_text().splitlines()[-1].split('=', 1)[1]
            core.confirm()
        confirmations = [line for line in self.output.read_text().splitlines() if line.startswith('confirmation=')]
        self.assertEqual(confirmations, [f'confirmation=Linux-X64:linux:{SHA}:123:2',
                                         f'confirmation=Windows-X64:platform:{SHA}:123:2'])

    def test_required_step(self):
        os.environ['VERIFIED'] = core.identity('Linux')
        for step in ('CHECKOUT', 'JAVA', 'DEPENDENCIES', 'VERIFY', 'FIXTURES', 'LINT'):
            for outcome in ('failure', 'skipped'):
                with self.subTest(step=step, outcome=outcome), patch.dict(os.environ, {step: outcome}):
                    self.assertRaises(ValueError, core.confirm)
        self.assertFalse(self.output.exists())

    def test_wrong_identity(self):
        self.assertRaises(ValueError, core.record_verification, 'linux', 'b' * 40)
        self.assertRaises(ValueError, core.record_verification, 'platform', SHA)
        for value in ('', core.identity('Windows'), core.identity('Linux')[:-1] + '1'):
            os.environ['VERIFIED'] = value
            self.assertRaises(ValueError, core.confirm)
        self.assertFalse(self.output.exists())

    def test_incomplete_build(self):
        def gradle(*args, env, **kwargs):
            Path(env['BLASTER_CI_OUTCOMES']).write_text(json.dumps(outcomes))
            return subprocess.CompletedProcess(args, 0)

        original = Path.cwd()
        self.addCleanup(os.chdir, original)
        os.chdir(self.output.parent)
        with patch('subprocess.check_output', return_value=SHA), patch('subprocess.run', gradle), \
                patch('core_result.publish') as publish, contextlib.redirect_stdout(io.StringIO()):
            for required, tasks in [([], {}), ([':new:test'], {}), ([':absent:test'], {':absent:test': 'passed'})]:
                outcomes = {'required': required, 'tasks': tasks}
                self.assertEqual(verify('linux'), 1)
                publish.assert_not_called()
            os.environ['RUNNER_OS'] = 'Windows'
            self.assertEqual(verify('platform'), 0)
            publish.assert_called_once_with('verified', core.identity('Windows'))

    def test_required_job_wiring(self):
        workflows = Path(__file__).resolve().parents[1] / 'workflows'
        workflow = (workflows / 'core.yml').read_text()
        job = workflow.split('  required:\n', 1)[1].split('    steps:', 1)[0]
        self.assertIn('    if: always()\n', job)
        self.assertIn('    needs: [linux, windows]\n', job)
        self.assertIn("github.event_name == 'pull_request' && 'Core required' || 'Core push result'", job)
        names = [path.name for path in workflows.glob('*.y*ml') for line in path.read_text().splitlines()
                 if line.strip().startswith('name:') and 'Core required' in line]
        self.assertEqual(names, ['core.yml'])

    def test_pr_decision(self):
        workflow = Path(__file__).resolve().parents[1] / 'workflows/core.yml'
        script = workflow.read_text().split('  required:\n', 1)[1].split('        run: |\n', 1)[1]
        decision = compile(textwrap.dedent(script), str(workflow), 'exec')
        os.environ.update(GITHUB_EVENT_NAME='pull_request', HEAD_SHA='b' * 40, BASE_SHA='c' * 40,
                          GITHUB_STEP_SUMMARY=str(self.output))

        def evaluate(results):
            os.environ['RESULTS'] = json.dumps(results)
            with contextlib.redirect_stdout(io.StringIO()):
                exec(decision, {})

        jobs = {os_name.lower(): {'result': 'success', 'outputs': {'confirmation': core.identity(os_name)}}
                for os_name in core.PROFILES}
        with patch.dict(os.environ, {'GITHUB_EVENT_NAME': 'push'}):
            evaluate(jobs)
            self.assertNotIn('Core required', self.output.read_text())
        evaluate(jobs)
        self.assertIn('## Core required', self.output.read_text())
        self.assertRaises(SystemExit, evaluate, {})
        for job, data in jobs.items():
            other = 'windows' if job == 'linux' else 'linux'
            self.assertRaises(SystemExit, evaluate, {job: data})
            self.assertRaises(SystemExit, evaluate, {job: data, other: data})
            for status in ('failure', 'skipped', 'neutral', 'cancelled', 'timed_out', 'pending', ''):
                with self.subTest(job=job, status=status):
                    self.assertRaises(SystemExit, evaluate, {**jobs, job: {**data, 'result': status}})
            for outputs in ({}, {'confirmation': ''}):
                self.assertRaises(SystemExit, evaluate, {**jobs, job: {**data, 'outputs': outputs}})
        for key, value in [('GITHUB_SHA', 'd' * 40), ('GITHUB_RUN_ATTEMPT', '3'),
                           ('GITHUB_RUN_ID', '456')]:
            with patch.dict(os.environ, {key: value}):
                self.assertRaises(SystemExit, evaluate, jobs)


if __name__ == '__main__':
    unittest.main()
