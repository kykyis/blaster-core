#!/usr/bin/env python3
"""Summarize Linux diagnostic reports against the accepted diagnostic snapshot."""

from collections import Counter
import html
import json
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET


from diagnostic_pmd import pmd


def spotbugs(report):
    root = ET.parse(report).getroot()
    for finding in root.findall('BugInstance'):
        owner = finding.find('Class').attrib['classname']
        member = finding.find('Method')
        if member is None:
            member = finding.find('Field')
        symbol = member.attrib.get('name', '') + member.attrib.get('signature', '') if member is not None else ''
        source = finding.find('SourceLine')
        location = f'{source.attrib["sourcepath"]}:{source.attrib.get("start", "?")}' if source is not None else owner
        yield (finding.attrib['type'], owner, symbol), location


def forbidden(report):
    pattern = r'Forbidden method invocation: ([^\n]+)\n[^\n]*?\bin (\S+) \(([^\n]+)\)'
    for rule, owner, location in re.findall(pattern, report.read_text(encoding='utf-8')):
        yield (rule, owner, ''), location


def summarize():
    reports = Path('build/reports')
    baseline = json.loads(Path('gradle/quality/diagnostic-baseline.json').read_text(encoding='utf-8'))
    tools = [
        ('SpotBugs', [reports / 'spotbugs' / f'blaster-{module}.xml'
                      for module in ('core', 'http-netty', 'data-jdbc')], spotbugs),
        ('Forbidden APIs', [reports / 'forbidden-apis' / f'forbidden{kind}Scan.txt'
                            for kind in ('Clock', 'Executor')], forbidden),
    ]
    lines = ['', '### Linux static diagnostics', '', f'- Baseline `{baseline["sha"]}`']
    outcome = os.getenv('BLASTER_DIAGNOSTICS_OUTCOME')
    if outcome and outcome != 'success':
        return lines + [f'- Scan status **{html.escape(outcome)}**. See the static diagnostics step.']
    try:
        _, findings, ambiguous = pmd(reports / 'readability/cognitive-20.xml')
        accepted = baseline['scopes']['PMD']['production']
        remaining = Counter(tuple(key) for key in accepted['findings'])
        new = Counter(key for key, _ in findings) - remaining
        lines.append(f'- PMD · {len(findings) + len(ambiguous)} findings, {sum(new.values())} new')
        lines.extend(f'  - Ambiguous {html.escape(rule)} at {html.escape(location)}'
                     for rule, location in ambiguous[:5])
    except (OSError, ET.ParseError, KeyError, ValueError) as error:
        lines.append(f'- PMD unavailable ({html.escape(str(error))}). See the static diagnostics step.')
    for name, paths, read in tools:
        try:
            findings = [finding for path in paths for finding in read(path)]
        except (OSError, ET.ParseError, KeyError) as error:
            lines.append(f'- {name} unavailable ({type(error).__name__}). See the static diagnostics step.')
            continue
        remaining = Counter(tuple(key) for key in baseline['legacyFindings'][name])
        new = []
        for key, location in findings:
            if remaining[key]:
                remaining[key] -= 1
            else:
                new.append((key[0], location))
        counts = ', '.join(f'{html.escape(rule)} × {count}' for rule, count in sorted(Counter(rule for rule, _ in new).items()))
        lines.append(f'- {name} · {len(findings)} findings, {len(new)} new' + (f' ({counts})' if counts else ''))
        lines.extend(f'  - `{html.escape(rule)}` at `{html.escape(location)}`' for rule, location in sorted(new)[:5])
    return lines


if __name__ == '__main__':
    summary = '\n'.join(summarize()) + '\n'
    print(summary)
    if path := os.getenv('GITHUB_STEP_SUMMARY'):
        with open(path, 'a', encoding='utf-8') as output:
            output.write(summary)
