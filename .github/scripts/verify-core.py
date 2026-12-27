#!/usr/bin/env python3
"""Run the Core verification entry point and require fresh Gradle task outcomes."""

import argparse
import html
import json
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET

from core_result import record_verification


def failed_test_names(root):
    failures = []
    for report in sorted(root.glob('**/build/test-results/test/TEST-*.xml')):
        try:
            suite = ET.parse(report).getroot()
        except ET.ParseError:
            continue  # The Gradle verifier reports invalid XML during the build.
        for case in suite.findall('testcase'):
            if any(case.find(tag) is not None for tag in ('failure', 'error')):
                failures.append(f"{case.attrib['classname']}.{case.attrib['name']}")
    return failures


def read_outcomes(report):
    if not report.is_file():
        return {'required': [], 'tasks': {}}
    return json.loads(report.read_text(encoding='utf-8'))


def coverage_lines(report):
    line_counter = ET.parse(report).getroot().find("counter[@type='LINE']")
    if line_counter is None:
        return 'no executable lines'
    covered = int(line_counter.attrib['covered'])
    total = covered + int(line_counter.attrib['missed'])
    return f'{covered}/{total} lines covered'


def coverage_summary(required):
    reports = [('Aggregate', Path('build/reports/jacoco/aggregate/coverage.xml'))]
    for task in required:
        if task.endswith(':test') and task != ':architecture-tests:test':
            module = task.removesuffix(':test').removeprefix(':')
            reports.append((module, Path(*module.split(':')) / 'build/reports/jacoco/coverage/coverage.xml'))
    lines = ['', '### JaCoCo coverage', '']
    missing = []
    for module, report in reports:
        try:
            lines.append(f'- {module}: {coverage_lines(report)}')
        except (OSError, ET.ParseError, KeyError, ValueError):
            lines.append(f'- {module}: report unavailable')
            missing.append(module)
    lines.append('- Scope: instrumented Gradle test JVMs. Separate CLI JVMs are excluded.')
    return lines, missing


def verify(mode):
    wrapper = ['.\\gradlew.bat'] if os.name == 'nt' else ['bash', '.github/scripts/gradle-with-central-retry.sh']
    tasks = ['check' if mode == 'linux' else 'platformCheck', 'assemble', ':blaster-cli:installDist']
    if mode == 'linux':
        tasks += ['-Pcoverage', 'coverageReport']
    arguments = ['--no-daemon', '--rerun-tasks', '--console=plain', *tasks]
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip()
    with tempfile.TemporaryDirectory(prefix='blaster-verification-') as scratch:
        report = Path(scratch) / 'outcomes.json'
        env = dict(os.environ, BLASTER_CI_MODE=mode, BLASTER_CI_OUTCOMES=str(report))
        exit_code = subprocess.run(wrapper + arguments, env=env, check=False).returncode
        outcomes = read_outcomes(report)

    required = outcomes['required']
    results = outcomes['tasks']
    missing = [task for task in required if results.get(task) != 'passed']
    failures = sorted(task for task, result in results.items() if result == 'failed')
    coverage, missing_reports = coverage_summary(required) if mode == 'linux' and exit_code == 0 else ([], [])
    passed = exit_code == 0 and bool(required) and not missing and not missing_reports
    job = os.getenv('BLASTER_CHECK_NAME', 'Core verification')
    lines = [f'## {html.escape(job)}', '', f'- Checked SHA `{sha}`']
    if head := os.getenv('BLASTER_HEAD_SHA'):
        lines.append(f'- PR head SHA `{head}`')
    display_wrapper = '.\\gradlew.bat' if os.name == 'nt' else './gradlew'
    lines += [f'- Required result **{"passed" if passed else "failed"}**',
              f'- Reproduce with `{display_wrapper} {" ".join(arguments)}`']
    if run_id := os.getenv('GITHUB_RUN_ID'):
        lines.append(f'- [Checks]({os.environ["GITHUB_SERVER_URL"]}/{os.environ["GITHUB_REPOSITORY"]}/actions/runs/{run_id})')
    if not required:
        lines.append('- Gradle produced no verification outcomes. See the verification step for setup or configuration errors.')
    if exit_code:
        lines.append(f'- Gradle exited with status {exit_code}. See the verification step for details.')
    lines += [f'- Failed Gradle task `{html.escape(task)}`' for task in failures]
    lines += [f'- Failed JUnit test `{html.escape(test)}`' for test in failed_test_names(Path.cwd())[:8]]
    if mode == 'platform':
        lines.append('- Spotless, ArchUnit and diagnostics run on Linux.')
    if required:
        lines += ['', '| Required Gradle task | Outcome |', '| --- | --- |']
        lines += [f'| `{task}` | {results.get(task, "missing")} |' for task in required]
    lines += coverage
    summary = '\n'.join(lines) + '\n'
    print(summary)
    if summary_path := os.getenv('GITHUB_STEP_SUMMARY'):
        with open(summary_path, 'a', encoding='utf-8') as output:
            output.write(summary)
    if passed and os.getenv('BLASTER_RECORD_CORE') == 'true':
        record_verification(mode, sha)
    return 0 if passed else 1


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=['linux', 'platform'])
    mode = parser.parse_args()
    raise SystemExit(verify(mode.mode))
