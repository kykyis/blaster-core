#!/usr/bin/env python3
"""Summarize diagnostic reports against the accepted diagnostic snapshot."""

from collections import Counter
import html
import os
from pathlib import Path
import re
import stat
import sys
import xml.etree.ElementTree as ET

from pmd_approvals import audit
from diagnostic_pmd import ReportError, pmd, read_json, sha256


QUALITY = Path('gradle/quality')
HINT_LIMIT = 5
REPORTS = Path('build/reports')
INVENTORY = REPORTS / 'readability/inputs'
ALL_SCOPES = ('production', 'tests', 'standalone', 'starter', 'tooling')
PROFILES = {'all': ALL_SCOPES, 'production': ('production',), 'none': ()}
LEVELS = {'15': '15', '20': '20', '25': '25'}


def require_report(path):
    # The checkout is private to the build. Reject existing redirections at every level.
    current = Path('.')
    for part in path.parts:
        current /= part
        info = current.lstat()
        expected = stat.S_ISREG if current == path else stat.S_ISDIR
        if not expected(info.st_mode) or (getattr(info, 'st_file_attributes', 0)
                                          & stat.FILE_ATTRIBUTE_REPARSE_POINT):
            raise ReportError(f'Unsafe diagnostic path: {current}')
    return path


def read_pmd(report, scope):
    require_report(report)
    require_report(report.with_suffix('.xml.json'))
    return pmd(report, scope, require_report(INVENTORY / f'{scope}.txt'))



def spotbugs(report, scope):
    root = ET.parse(report).getroot()
    if root.tag != 'BugCollection':
        raise ReportError('Unexpected SpotBugs XML root')
    errors = root.find('Errors')
    totals = root.find('FindBugsSummary')
    if errors is None or totals is None or int(totals.attrib['total_classes']) <= 0:
        raise ReportError('Missing SpotBugs scan totals or no classes scanned')
    if int(errors.attrib['errors']) or int(errors.attrib['missingClasses']):
        raise ReportError('SpotBugs reported analysis errors or missing classes')
    project = root.find('Project')
    if project is None or not any(f'/{scope}/build/' in (jar.text or '').replace(chr(92), '/')
                                  for jar in project.findall('Jar')):
        raise ReportError(f'SpotBugs input does not match {scope}')
    findings = []
    for finding in root.findall('BugInstance'):
        owner = finding.find('Class').attrib['classname']
        member = finding.find('Method')
        if member is None:
            member = finding.find('Field')
        symbol = member.attrib.get('name', '') + member.attrib.get('signature', '') if member is not None else ''
        source = finding.find('SourceLine')
        location = f'{source.attrib["sourcepath"]}:{source.attrib.get("start", "?")}' if source is not None else owner
        findings.append(((finding.attrib['type'], owner, symbol), location))
    if len(findings) != int(totals.attrib['total_bugs']):
        raise ReportError('SpotBugs findings do not match reported total')
    configuration = sha256(QUALITY / 'spotbugs-include.xml')
    return {'version': root.attrib['version'], 'configuration': configuration}, findings, []


class CoverageGap(Exception):
    """The scan completed with a known gap in role coverage."""


def coverage_problem(text):
    reasons = [line for line in text.splitlines() if line.startswith((
        'Expected area has no classes', 'Missing class:', 'Unexpected class:',
        'Delegation outside scope:', 'Scanner processed ', 'Scan input has no classes'))]
    if not reasons:
        raise ReportError('Missing reason for incomplete coverage')
    details = ' · '.join(reasons[:HINT_LIMIT])
    return f'{len(reasons)} coverage issues · {details}'


def forbidden(report, scope):
    text = report.read_text(encoding='utf-8')
    header = re.match(
        r'Forbidden APIs (\S+)\nClass patterns: ([^\n]+)\nExit: ([^\n]+)\nStatus: ([^\n]+)\n', text)
    if header is None:
        raise ReportError('Missing Forbidden APIs scan header')
    status = header[4]
    if status not in ('CLEAN', 'FINDINGS', 'INCOMPLETE') or header[3] not in ('0', '1'):
        raise ReportError(f'Forbidden APIs failed with exit {header[3]}')
    totals = re.search(r'Scanned (\d+) class file\(s\).*?, (\d+) error\(s\)\.', text)
    if totals is None or int(totals[1]) <= 0:
        raise ReportError('Missing Forbidden APIs scan totals or no classes scanned')
    if f'forbidden-{scope}.txt' not in text:
        raise ReportError(f'Forbidden APIs input does not match {scope}')
    pattern = r'Forbidden method invocation: ([^\n]+)\n[^\n]*?\bin (\S+) \(([^\n]+)\)'
    findings = [((rule, owner, ''), location) for rule, owner, location in re.findall(pattern, text)]
    if (len(findings) != int(totals[2]) or bool(findings) != (header[3] == '1')
            or (status != 'INCOMPLETE' and bool(findings) != (status == 'FINDINGS'))):
        raise ReportError('Forbidden APIs scan totals do not match parsed findings')
    if status == 'INCOMPLETE':
        if scope not in ('clock', 'executor'):
            raise ReportError(f'Unexpected incomplete coverage for {scope}')
        raise CoverageGap(coverage_problem(text))
    expected = re.findall(r'^Expected: (.+)$', text, re.M)
    actual = re.findall(r'^Actual: (.+)$', text, re.M)
    staged = set(actual)
    processed = int(totals[1])
    if (len(expected) != processed or len(actual) != processed or len(set(expected)) != processed
            or staged != set(expected) or f'Expected classes: {processed}\n' not in text
            or f'Actual input classes: {processed}\n' not in text):
        raise ReportError('Forbidden APIs class inventory does not match processed classes')
    if any(key[1] not in staged for key, _ in findings):
        raise ReportError('Forbidden APIs finding outside scanned classes')
    metadata = {'version': header[1], 'patterns': header[2],
                'configuration': sha256(QUALITY / f'forbidden-{scope}.txt')}
    if scope == 'resource':
        ownership = Counter(re.findall(r'^(Documented owner|Ownership review|Missing ownership site):', text, re.M))
        if ownership['Documented owner'] + ownership['Ownership review'] != len(findings):
            raise ReportError('Resource ownership count does not match findings')
        metadata['ownership'] = ownership
    return metadata, findings, []


def quoted(value):
    return '<code>' + html.escape(str(value)) + '</code>'


def comparison(tool, scope, data, accepted):
    metadata, findings, ambiguous = data
    label = f'{tool} / {scope}'
    lines = [f'- **{label}** · {len(findings) + len(ambiguous)} findings']
    for category, count in sorted(metadata.get('ownership', {}).items()):
        lines.append(f'  - {category} · {count}')
    if scope == 'resource' and any(key != 'Documented owner' for key in metadata['ownership']):
        lines[0] += ' · ownership changed, review required'
        return lines
    if accepted is None:
        lines[0] += ' · baseline missing'
        return lines
    if accepted.get('status') == 'INCOMPLETE':
        lines[0] += ' · incomplete baseline coverage'
        return lines
    checks = ('version', 'configuration', 'patterns', 'scopeDefinition', 'sourceRulesetSha256')
    if any(metadata.get(key) != accepted.get(key) for key in checks):
        lines[0] += ' · incompatible tool version or configuration'
        return lines

    current = Counter(key for key, _ in findings)
    previous = Counter(tuple(key) for key in accepted['findings'])
    unresolved = Counter(rule for rule, _ in ambiguous)
    historical = Counter(key[0] for key in accepted.get('ambiguous', []))
    rules = {key[0] for key in current | previous} | unresolved.keys() | historical.keys()
    if tool == 'PMD':
        rules |= metadata['rules'].keys() | accepted['rules'].keys()

    new = Counter()
    for rule in sorted(rules):
        title = '  - ' + quoted(rule)
        if (tool == 'PMD' and rule in ('DenseStatementBlock', 'ComplexLambdaBody')
                and rule in metadata['rules'] and rule in accepted['rules']
                and metadata.get('pilotInputs') != accepted.get('pilotInputs')):
            lines.append(f'{title} · incompatible pilot configuration')
            continue
        if tool == 'PMD' and (metadata['rules'].get(rule) is None or
                              metadata['rules'].get(rule) != accepted['rules'].get(rule)):
            count = sum(value for key, value in current.items() if key[0] == rule) + unresolved[rule]
            lines.append(f'{title} · {count} findings · baseline missing or incompatible rule')
            continue
        if unresolved[rule] or historical[rule]:
            lines.append(f'{title} · incomplete identity comparison'
                         f' · {unresolved[rule]} current and {historical[rule]} historical ambiguous')
            continue
        rule_current = Counter({key: count for key, count in current.items() if key[0] == rule})
        rule_previous = Counter({key: count for key, count in previous.items() if key[0] == rule})
        rule_new = rule_current - rule_previous
        new.update(rule_new)
        lines.append(f'{title} · {sum((rule_current & rule_previous).values())} existing'
                     f' · {sum(rule_new.values())} new · {sum((rule_previous - rule_current).values())} resolved')
    if not rules:
        lines.append('  - 0 existing · 0 new · 0 resolved')

    hints = [f'Ambiguous {quoted(rule)} at {quoted(location)}' for rule, location in sorted(ambiguous)]
    for key, location in sorted(findings):
        if new[key]:
            hints.append(f'New {quoted(key[0])} at {quoted(location)}')
            new[key] -= 1
    lines.extend(f'  - {hint}' for hint in hints[:HINT_LIMIT])
    if len(hints) > HINT_LIMIT:
        lines.append(f'  - {len(hints) - HINT_LIMIT} more locations in the diagnostic report')
    return lines


def verify_configuration(tool, scope, metadata):
    approved = read_json(QUALITY / 'bytecode-review.json')[tool]
    if tool == 'Forbidden APIs':
        approved['configuration'] = approved.pop('configurations')[scope]
    for field in ('version', 'configuration', 'patterns'):
        if approved.get(field) != metadata.get(field):
            raise ReportError(f'Unreviewed {tool} {field} for {scope}')


def review_bytecode(tool, scope, data, report):
    metadata, findings, _ = data
    verify_configuration(tool, scope, metadata)
    module = scope if tool == 'SpotBugs' else 'blaster-core'
    root = Path(module) / 'build/diagnostics/classes'
    compiled = Counter('.'.join(path.relative_to(root).with_suffix('').parts)
                       for path in root.rglob('*.class'))
    if tool == 'SpotBugs':
        summary = ET.parse(report).getroot().find('FindBugsSummary')
        scanned = Counter(node.attrib['class'] for node in summary.iter('ClassStats'))
        if len(compiled) != int(summary.attrib['total_classes']):
            raise ReportError(f'SpotBugs class count differs from {module} output')
    else:
        scanned = Counter(re.findall(r'^Actual: (.+)$', report.read_text(encoding='utf-8'), re.M))
    if not compiled or compiled != scanned:
        raise ReportError(f'Class inventory mismatch for {module}')

    if tool == 'Forbidden APIs' and scope == 'resource':
        # ResourceOwnership joins each scan location to a unique bytecode site.
        if metadata['ownership'] != Counter({'Documented owner': 11}):
            raise ReportError(f"Resource ownership differs from the 11 approved sites: {metadata['ownership']}")
    elif findings:
        key, location = findings[0]
        raise ReportError(f'Unapproved {key[0]} at {location}')


def bytecode_inputs(reports, tool):
    if tool == 'SpotBugs':
        for scope in ('blaster-core', 'blaster-http-netty', 'blaster-data-jdbc'):
            yield scope, reports / 'spotbugs' / f'{scope}.xml', spotbugs
    elif tool == 'Forbidden APIs':
        for scope in ('clock', 'executor', 'resource'):
            yield scope, reports / 'forbidden-apis' / f'forbidden{scope.capitalize()}Scan.txt', forbidden
    else:
        raise ReportError(f'Unknown bytecode tool: {tool}')


def check_bytecode(reports, tool):
    lines = [f'### Required {tool}', '']
    errors = []
    for scope, path, read in bytecode_inputs(reports, tool):
        try:
            data = read(require_report(path), scope)
            review_bytecode(tool, scope, data, path)
            lines.append(f'- {scope}: passed, {len(data[1])} findings')
        except (CoverageGap, OSError, ET.ParseError, AttributeError, KeyError, TypeError, ValueError) as error:
            errors.append(f'{scope} ({path}): {error}')
    if errors:
        raise ReportError('\n'.join(errors))
    return lines


def verify_inventory(scopes):
    expected = {p.as_posix() for p in Path('.').rglob('*.java')
                if not {'.git', '.gradle', 'build'}.intersection(p.parts)}
    observed = Counter(path for scope in scopes
                       for path in require_report(INVENTORY / f'{scope}.txt').read_text(encoding='utf-8').splitlines())
    if observed != Counter(expected):
        missing = sum((Counter(expected) - observed).values())
        extra = sum((observed - Counter(expected)).values())
        raise ReportError(f'PMD input mismatch: {missing} missing, {extra} unexpected')


MANDATORY_PMD = {'CognitiveComplexity', 'NcssCount', 'DenseStatementBlock', 'ComplexLambdaBody'}


def check_pmd():
    scopes = ALL_SCOPES
    approvals = read_json(QUALITY / 'pmd-approvals.json')
    verify_pmd_inputs(scopes, approvals)
    lines = ['### Required PMD', '', '- Rules: ' + ', '.join(sorted(MANDATORY_PMD))]
    errors = []
    for scope in scopes:
        suffix = '' if scope == 'production' else f'-{scope}'
        path = INVENTORY.parent / f'cognitive-20{suffix}.xml'
        try:
            data = read_pmd(path, scope)
            metadata, _, _ = data
            if set(metadata['rules']) != MANDATORY_PMD:
                raise ReportError(f"Unexpected PMD rule set: {sorted(metadata['rules'])}")
            matched, _ = audit(approvals, scope, data, require_clean=True)
            lines.append(f'- {scope}: passed, {matched} approved')
        except (OSError, ET.ParseError, AttributeError, KeyError, TypeError, ValueError) as error:
            errors.append(f'{scope} ({path}): {error}')
    if errors:
        raise ReportError('\n'.join(errors))
    return lines


def verify_pmd_inputs(pmd_scopes, approvals):
    if tuple(pmd_scopes) != ALL_SCOPES:
        raise ReportError('PMD review requires all five scopes')
    verify_inventory(pmd_scopes)
    if any(group['scope'] not in pmd_scopes for group in approvals['groups']):
        raise ReportError('PMD approval outside the reviewed scopes')


def summarize(level, pmd_scopes, verify_approvals=False, review=False):
    reports = REPORTS
    baseline_path = QUALITY / 'diagnostic-baseline.json'
    baseline = read_json(baseline_path) if baseline_path.exists() else {}
    compatible = baseline.get('schemaVersion') == 2
    scopes = baseline['scopes'] if compatible else {}
    label = quoted(baseline['sha']) if compatible else 'missing or incompatible'
    lines = ['', '### Static diagnostics', '', '- Baseline ' + label]

    forbidden_path = QUALITY / 'forbidden-baseline.json'
    if forbidden_path.is_file():
        snapshot = read_json(forbidden_path)
        scopes['Forbidden APIs'] = snapshot['scopes']['Forbidden APIs']
        lines.append(f"- Forbidden APIs baseline {quoted(snapshot['sha'])}")

    inputs = []
    for scope in pmd_scopes:
        suffix = '' if scope == 'production' else f'-{scope}'
        inputs.append(('PMD', scope, reports / 'readability' / f'cognitive-{level}{suffix}.xml', read_pmd))
    for tool in ('SpotBugs', 'Forbidden APIs'):
        inputs.extend((tool, *entry) for entry in bytecode_inputs(reports, tool))

    approvals = read_json(QUALITY / 'pmd-approvals.json') if verify_approvals or review else None
    if review:
        verify_pmd_inputs(pmd_scopes, approvals)
    for tool, scope, path, read in inputs:
        try:
            data = read(require_report(path), scope)
            lines.extend(comparison(tool, scope, data, scopes.get(tool, {}).get(scope)))
            if approvals is not None and tool == 'PMD':
                approved, pending = audit(approvals, scope, data, require_clean=review)
                lines.append(f'  - Exact approvals: {approved} matched, {pending} pending review')
            elif review:
                review_bytecode(tool, scope, data, path)
        except CoverageGap as error:
            if review:
                raise ReportError(f'{tool} / {scope}: {error}') from error
            lines.append(f'- **{tool} / {scope}** · incomplete · {html.escape(str(error))}')
        except (OSError, ET.ParseError, AttributeError, KeyError, TypeError, ValueError) as error:
            raise ReportError(f'{tool} / {scope} ({path}): {error}') from error
    if review:
        lines.append('- **Diagnostic review passed**')
    return lines


if __name__ == '__main__':
    args = sys.argv[1:]
    review = args == ['--review']
    mandatory = {
        '--check-pmd': ('PMD', 'checkPmd'),
        '--check-forbidden': ('Forbidden APIs', 'checkForbiddenApis'),
        '--check-spotbugs': ('SpotBugs', 'checkSpotBugs'),
    }.get(args[0]) if len(args) == 1 else None
    if mandatory:
        tool, task = mandatory
    status = 0
    try:
        if Path.cwd() != Path(__file__).resolve().parents[2]:
            raise ReportError('Unsafe diagnostic path: run from the checkout root')
        if mandatory:
            lines = check_pmd() if tool == 'PMD' else check_bytecode(REPORTS, tool)
        elif review:
            lines = summarize('20', ALL_SCOPES, review=True)
        elif (len(args) == 3 and args[0] == '--diagnostics'
              and args[1] in PROFILES and args[2] in LEVELS):
            lines = summarize(LEVELS[args[2]], PROFILES[args[1]],
                              os.getenv('BLASTER_AUDIT_PMD') == 'true')
        else:
            raise ReportError('Invalid diagnostic arguments')
        summary = '\n'.join(lines) + '\n'
    except (OSError, ValueError, KeyError, TypeError) as error:
        if not mandatory:
            command = 'reviewDiagnostics' if review else 'diagnostics'
            sys.exit(f'Diagnostics failed: {error}. Run ./gradlew {command}')
        summary = f'### Required {tool} failed\n\n<pre>{html.escape(str(error))}</pre>\nRun `./gradlew {task}`.\n'
        status = 1
    if path := os.getenv('GITHUB_STEP_SUMMARY'):
        with open(path, 'a', encoding='utf-8') as output:
            output.write(summary)
    print(summary)
    sys.exit(status)
