#!/usr/bin/env python3
"""Summarize Linux diagnostic reports against the accepted diagnostic snapshot."""

from collections import Counter
import html
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET

from diagnostic_scan import checked_reader, current_classpaths
from diagnostic_pmd import IncompleteReport, PMD_SCOPES, ReportError, current_pmd_inputs, pmd, read_json, sha256


QUALITY = Path('gradle/quality')
HINT_LIMIT = 5


def spotbugs(report, scope):
    root = ET.parse(report).getroot()
    if root.tag != 'BugCollection':
        raise ReportError('Unexpected SpotBugs XML root')
    errors = root.find('Errors')
    totals = root.find('FindBugsSummary')
    if errors is None or totals is None or int(totals.attrib['total_classes']) <= 0:
        raise IncompleteReport('Missing SpotBugs scan totals or no classes scanned')
    if int(errors.attrib['errors']) or int(errors.attrib['missingClasses']):
        raise ReportError('SpotBugs reported analysis errors or missing classes')
    project = root.find('Project')
    if project is None or not any(f'/{scope}/build/' in (jar.text or '').replace(chr(92), '/')
                                  for jar in project.findall('Jar')):
        raise IncompleteReport(f'SpotBugs input does not match {scope}')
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
        raise IncompleteReport('SpotBugs findings do not match reported total')
    configuration = sha256(QUALITY / 'spotbugs-include.xml')
    return {'version': root.attrib['version'], 'configuration': configuration}, findings, []


def coverage_problem(text):
    reasons = [line for line in text.splitlines() if line.startswith((
        'Expected area has no classes', 'Missing class:', 'Unexpected class:',
        'Delegation outside scope:', 'Scanner processed ', 'Scan input has no classes'))]
    if not reasons:
        return 'Forbidden APIs coverage is incomplete'
    details = ' · '.join(reasons[:HINT_LIMIT])
    return f'{len(reasons)} coverage issues · {details}'


def forbidden(report, scope):
    text = report.read_text(encoding='utf-8')
    header = re.match(
        r'Forbidden APIs (\S+)\nClass patterns: ([^\n]+)\nExit: ([^\n]+)\n(?:Status: ([^\n]+)\n)?', text)
    if header is None:
        raise IncompleteReport('Missing Forbidden APIs scan header')
    status = header[4]
    if status == 'INCOMPLETE':
        raise IncompleteReport(coverage_problem(text))
    if status not in (None, 'CLEAN', 'FINDINGS') or header[3] not in ('0', '1'):
        raise ReportError(f'Forbidden APIs failed with exit {header[3]}')
    totals = re.search(r'Scanned (\d+) class file\(s\).*?, (\d+) error\(s\)\.', text)
    if totals is None or int(totals[1]) <= 0:
        raise IncompleteReport('Missing Forbidden APIs scan totals or no classes scanned')
    if f'forbidden-{scope}.txt' not in text:
        raise IncompleteReport(f'Forbidden APIs input does not match {scope}')
    pattern = r'Forbidden method invocation: ([^\n]+)\n[^\n]*?\bin (\S+) \(([^\n]+)\)'
    findings = [((rule, owner, ''), location) for rule, owner, location in re.findall(pattern, text)]
    if (len(findings) != int(totals[2]) or bool(findings) != (header[3] == '1')
            or (status is not None and bool(findings) != (status == 'FINDINGS'))):
        raise ReportError('Forbidden APIs scan totals do not match parsed findings')
    metadata = {'version': header[1], 'patterns': header[2],
                'configuration': sha256(QUALITY / f'forbidden-{scope}.txt')}
    if scope == 'resource':
        metadata['ownership'] = Counter(re.findall(r'^(Documented owner|Ownership review):', text, re.M))
    return metadata, findings, []


def quoted(value):
    return '<code>' + html.escape(str(value)) + '</code>'


def comparison(tool, scope, data, accepted):
    metadata, findings, ambiguous = data
    label = f'{tool} / {scope}'
    lines = [f'- **{label}** · {len(findings) + len(ambiguous)} findings']
    for category, count in sorted(metadata.get('ownership', {}).items()):
        lines.append(f'  - {category} · {count}')
    if accepted is None:
        lines[0] += ' · baseline missing'
        return lines
    if accepted.get('status') == 'INCOMPLETE':
        lines[0] += ' · incomplete baseline coverage'
        return lines
    checks = ('version', 'configuration', 'patterns', 'scopeDefinition', 'sourceRulesetSha256')
    if any(metadata.get(key) != accepted[key] for key in checks if key in accepted):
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


def summarize():
    reports = Path('build/reports')
    baseline = read_json(QUALITY / 'diagnostic-baseline.json')
    lines = ['', '### Linux static diagnostics', '', '- Baseline ' + quoted(baseline['sha'])]
    if baseline['schemaVersion'] != 2:
        return lines + ['- **Error** · unsupported diagnostic baseline schema']
    outcome = os.getenv('BLASTER_DIAGNOSTICS_OUTCOME')
    if outcome == 'failure':
        lines.append('- **Error** · diagnostic step failed. Showing available reports.')
    elif outcome and outcome != 'success':
        return lines + [f'- **Incomplete** · scan status {quoted(outcome)}. See the static diagnostics step.']

    pmd_reports = {}
    for scope in PMD_SCOPES:
        suffix = '' if scope == 'production' else f'-{scope}'
        path = reports / 'readability' / f'cognitive-20{suffix}.xml'
        # Only production is expected in hosted diagnostics. Show locally requested scopes when present.
        if scope == 'production' or (not outcome and path.exists()):
            pmd_reports[scope] = path

    current_inputs = {}
    inventory_error = None
    if any(path.is_file() for path in pmd_reports.values()):
        try:
            current_inputs = current_pmd_inputs()
        except IncompleteReport as error:
            inventory_error = error

    def read_pmd(path, scope):
        if inventory_error is not None and path.is_file():
            raise inventory_error
        return pmd(path, scope, current_inputs=current_inputs)

    inputs = [('PMD', scope, path, read_pmd) for scope, path in pmd_reports.items()]
    modules = ('blaster-core', 'blaster-http-netty', 'blaster-data-jdbc')
    xml = [reports / 'spotbugs' / f'{module}.xml' for module in modules]
    classpaths = current_classpaths() if any((reports / tool / 'completed.json').is_file()
                                             for tool in ('spotbugs', 'forbidden-apis')) else {}
    read_xml = checked_reader(xml, '4.10.3', {'classes', 'classpath', 'filter', 'auxiliary'}, spotbugs, classpaths)
    inputs.extend(('SpotBugs', scope, path, read_xml) for scope, path in zip(modules, xml))
    areas = ('clock', 'executor', 'resource')
    logs = [reports / 'forbidden-apis' / f'forbidden{area.capitalize()}Scan.txt' for area in areas]
    read_log = checked_reader(logs, '3.11', {'classes', 'classpath', 'signatures', 'inventory', 'staged'},
                              forbidden, classpaths)
    inputs.extend(('Forbidden APIs', scope, path, read_log) for scope, path in zip(areas, logs))

    scopes = baseline['scopes']
    for tool, scope, path, read in inputs:
        try:
            lines.extend(comparison(tool, scope, read(path, scope), scopes.get(tool, {}).get(scope)))
        except (FileNotFoundError, IncompleteReport) as error:
            lines.append(f'- **{tool} / {scope}** · incomplete · {html.escape(str(error))}')
        except (OSError, ET.ParseError, AttributeError, KeyError, ValueError) as error:
            lines.append(f'- **{tool} / {scope}** · error · {html.escape(str(error))}')
    return lines


if __name__ == '__main__':
    summary = '\n'.join(summarize()) + '\n'
    print(summary)
    if path := os.getenv('GITHUB_STEP_SUMMARY'):
        with open(path, 'a', encoding='utf-8') as output:
            output.write(summary)
