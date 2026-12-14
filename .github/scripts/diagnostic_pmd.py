"""Extract and validate stable identities from a completed PMD run."""

import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import subprocess
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET


PMD_HELPER = Path(__file__).with_name('DiagnosticIdentity.java')
PMD_KINDS = {
    'CognitiveComplexity': {'method', 'constructor'},
    'NcssCount': {'method', 'constructor', 'type'},
    'DenseStatementBlock': {'block'},
    'ComplexLambdaBody': {'lambda'},
}
PMD_SCOPES = ('production', 'tests', 'standalone', 'starter', 'tooling')


class ReportError(ValueError):
    """Report input is corrupt or unusable."""


class IncompleteReport(ReportError):
    """The expected scan did not finish with usable results."""


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read_json(path):
    return json.loads(path.read_text(encoding='utf-8'))


def java_path(name):
    path = PurePosixPath(name.replace(chr(92), '/'))
    if path.is_absolute():
        try:
            path = Path(path).relative_to(Path.cwd())
        except ValueError as error:
            raise ReportError(f'Source outside the checkout: {name}') from error
    if '..' in path.parts or path.suffix != '.java':
        raise ReportError(f'Invalid Java source path: {name}')
    return path.as_posix()


def project(source):
    parts = PurePosixPath(source).parts
    if 'src' in parts:
        return ':' + ':'.join(parts[:parts.index('src')])
    return ':' + ':'.join(parts[:-1])


def source_index(sources, *, cwd=None):
    if not sources:
        return {}
    java = str(Path(os.environ['JAVA_HOME']) / 'bin' / 'java') if 'JAVA_HOME' in os.environ else 'java'
    with TemporaryDirectory() as temporary:
        inputs = Path(temporary) / 'sources.txt'
        inputs.write_text(''.join(f'{source}\n' for source in sorted(sources)), encoding='utf-8')
        process = subprocess.run([java, str(PMD_HELPER.resolve()), str(inputs)], cwd=cwd,
                                 capture_output=True, encoding='utf-8')
    if process.returncode:
        raise ReportError('Java identity extraction failed: ' + process.stderr.strip()[:500])

    index = {source: [] for source in sources}
    header, *rows = process.stdout.splitlines()
    if header != 'path\tstartLine\tstartColumn\tendLine\tendColumn\towner\tsignature\tkind':
        raise ReportError('Unexpected Java identity index header')
    for row in rows:
        source, start_line, start_column, end_line, end_column, owner, signature, kind = row.split('\t')
        index[source].append((kind, (int(start_line), int(start_column)),
                              (int(end_line), int(end_column)), owner, signature))
    return index


def current_pmd_inputs():
    wrapper = Path('gradlew.bat' if os.name == 'nt' else 'gradlew').resolve()
    command = [str(wrapper), '--offline', '--quiet', '--console=plain', 'readabilityCurrentInputs']
    try:
        completed = subprocess.run(command, check=True, capture_output=True, encoding='utf-8', timeout=60,
                                   env=dict(os.environ, BLASTER_DIAGNOSTIC_QUERY='1'))
        prefix = 'Readability current inputs: '
        payload, = [line[len(prefix):] for line in completed.stdout.splitlines() if line.startswith(prefix)]
        scopes = json.loads(payload)
        if not isinstance(scopes, dict) or set(scopes) != set(PMD_SCOPES):
            raise ValueError('Unexpected PMD inventory scopes')
        if any(not isinstance(paths, list) or not all(isinstance(path, str) for path in paths)
               for paths in scopes.values()):
            raise ValueError('Unexpected PMD inventory paths')
        return {scope: frozenset(paths) for scope, paths in scopes.items()}
    except (OSError, subprocess.SubprocessError, TypeError, ValueError) as error:
        raise IncompleteReport('Could not verify the current Java input inventory') from error


def pmd(report, scope='production', *, current_inputs):
    root = ET.parse(report).getroot()
    if root.tag != '{http://pmd.sourceforge.net/report/2.0.0}pmd':
        raise ReportError('Unexpected PMD XML root')
    if any(node.tag.rsplit('}', 1)[-1] in ('error', 'configerror', 'processingerror')
           for node in root):
        raise ReportError('PMD reported source or configuration errors')
    metadata_file = report.with_suffix('.xml.json')
    inventory = report.parent / 'inputs' / f'{scope}.txt'
    if not metadata_file.is_file() or not inventory.is_file():
        raise IncompleteReport('Missing PMD completion metadata or Java inputs')
    metadata = read_json(metadata_file)
    if metadata.get('schemaVersion') != 1:
        raise IncompleteReport('Unsupported PMD completion metadata')
    if metadata['scope'] != scope:
        raise IncompleteReport(f'Expected scope {scope}, got {metadata["scope"]}')
    if (metadata['reportSha256'] != sha256(report) or metadata['sourcesSha256'] != sha256(inventory)
            or metadata['version'] != root.attrib['version']):
        raise IncompleteReport('PMD report, Java inputs and completion metadata disagree')
    if metadata['sourceRulesetSha256'] != sha256(Path('gradle/quality/pmd.xml')):
        raise IncompleteReport('The PMD ruleset changed after the scan')
    if any(sha256(Path(path)) != digest for path, digest in metadata.get('pilotInputs', {}).items()):
        raise IncompleteReport('The PMD pilot changed after the scan')
    inputs = inventory.read_text(encoding='utf-8').splitlines()
    expected = frozenset(inputs)
    if not expected or len(expected) != len(inputs):
        raise IncompleteReport('Empty PMD input scope or repeated Java source')
    current = current_inputs[scope]
    if expected != current:
        added, removed = len(current - expected), len(expected - current)
        raise IncompleteReport(f'Java inputs changed after the PMD scan ({added} added, {removed} removed)')
    content = hashlib.sha256()
    for source in inputs:
        path = Path(java_path(source))
        content.update(source.encode('utf-8') + b'\0')
        content.update(hashlib.sha256(path.read_bytes()).digest())
    if content.hexdigest() != metadata['sourceContentSha256']:
        raise IncompleteReport('Java source content changed after the PMD scan')
    reports = {}
    for entry in root.findall('{*}file'):
        source = java_path(entry.attrib['name'])
        if source not in expected or source in reports:
            raise IncompleteReport(f'Unexpected or repeated PMD source: {source}')
        reports[source] = entry.findall('{*}violation')
    index = source_index(reports)

    findings, ambiguous = [], []
    for source, violations in reports.items():
        for finding in violations:
            rule = finding.attrib['rule']
            if rule not in metadata['rules']:
                raise ReportError(f'PMD finding from an undeclared rule: {rule}')
            point = (int(finding.attrib['beginline']), int(finding.attrib['begincolumn']))
            location = f'{source}:{point[0]}'
            kinds = PMD_KINDS.get(rule, set())
            candidates = [(start, end, owner, signature) for kind, start, end, owner, signature in index[source]
                          if kind in kinds and start <= point < end]
            # Nested classes, lambdas and blocks can all cover the locator. Use the innermost AST span.
            candidates.sort(key=lambda hit: (hit[0], (-hit[1][0], -hit[1][1])), reverse=True)
            if not candidates or (len(candidates) > 1 and candidates[0][:2] == candidates[1][:2]):
                ambiguous.append((rule, location))
                continue
            _, _, owner, signature = candidates[0]
            findings.append(((rule, project(source), source, owner, signature), location))
    return metadata, findings, ambiguous
