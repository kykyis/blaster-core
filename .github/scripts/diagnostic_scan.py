"""Validate a complete bytecode scan before comparing any scope with the baseline."""

import json
import os
from pathlib import Path
import subprocess

from diagnostic_pmd import IncompleteReport, read_json, sha256


def current_classpaths():
    wrapper = Path('gradlew.bat' if os.name == 'nt' else 'gradlew').resolve()
    command = [str(wrapper), '--offline', '--quiet', '--console=plain', 'diagnosticClasspaths']
    try:
        result = subprocess.run(command, check=True, capture_output=True, encoding='utf-8', timeout=60,
                                env=dict(os.environ, BLASTER_DIAGNOSTIC_QUERY='1'))
        prefix = 'Diagnostic classpaths: '
        payload, = [line[len(prefix):] for line in result.stdout.splitlines() if line.startswith(prefix)]
        data = json.loads(payload)
        if isinstance(data, dict):
            return data
    except (OSError, ValueError, subprocess.SubprocessError):
        pass
    return {}


def verify_entry(entry):
    path = Path(entry['path'])
    if 'files' in entry:
        if path.is_dir() and entry['files'] == {
                str(item.relative_to(path)): sha256(item) for item in path.rglob('*') if item.is_file()}:
            return
    elif path.is_file() and sha256(path) == entry['sha256']:
        return
    raise IncompleteReport(f'Scan input changed: {path.name}')


def verify_scan(paths, version, groups, classpaths):
    directory = paths[0].parent
    manifest = directory / 'inputs.json'
    if read_json(directory / 'completed.json')['sha256'] != sha256(manifest):
        raise IncompleteReport('Scan manifest changed after completion')
    record = read_json(manifest)
    attempts = Path('.gradle/blaster-diagnostics')
    attempt = (attempts / directory.name).read_text(encoding='utf-8')
    if not attempt or record.get('attempt') != attempt:
        raise IncompleteReport('Scan did not complete in the requested attempt')
    latest = attempts / 'latest'
    if not latest.is_file():
        raise IncompleteReport('Gradle initialization was not confirmed')
    if os.getenv('BLASTER_DIAGNOSTICS_OUTCOME') == 'failure' and attempt != latest.read_text(encoding='utf-8'):
        raise IncompleteReport('Scan belongs to an earlier diagnostic attempt')
    reports = record['reports']
    if (Path(record['checkout']) != Path.cwd() or record['schema'] != 2 or record['version'] != version
            or set(reports) != {path.name for path in paths}):
        raise IncompleteReport('Unexpected scan version or report set')
    for path in paths:
        item = reports[path.name]
        if sha256(path) != item['sha256']:
            raise IncompleteReport(f'Report changed: {path.name}')
        inputs = item['inputs']
        if (not item['runtime'].startswith('25') or not item['parameters']
                or set(inputs) != groups | {'configuration', 'jdk', 'tool'}):
            raise IncompleteReport('Incomplete scan metadata')
        live = classpaths.get(path.name)
        if not live:
            raise IncompleteReport(f'Cannot resolve current classpaths for {path.name}')
        for name in ('classes', 'classpath', 'tool'):
            if [entry['path'] for entry in inputs[name]] != live.get(name):
                raise IncompleteReport(f'Ordered scan inputs changed for {path.name} ({name})')
        for name, entries in inputs.items():
            if not entries and name != 'classpath':
                raise IncompleteReport(f'Missing scan inputs: {name}')
            for entry in entries:
                verify_entry(entry)


def checked_reader(paths, version, groups, parser, classpaths):
    try:
        verify_scan(paths, version, groups, classpaths)
    except (OSError, ValueError, TypeError, KeyError, AttributeError) as error:
        reason = str(error)

        def incomplete(path, scope):
            raise IncompleteReport(reason)
        return incomplete
    return parser
