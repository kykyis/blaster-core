#!/usr/bin/env python3
"""Verify the exact PMD rule identifiers and threshold boundaries in the fixture report."""

import argparse
from collections import Counter
from pathlib import Path
import xml.etree.ElementTree as ET


def verify(report, pilot):
    root = ET.parse(report).getroot()
    findings = [(Path(source.attrib['name']).name, item.attrib['rule'], item.attrib.get('method'))
                for source in root.findall('{*}file') for item in source.findall('{*}violation')]
    ncss = Counter((rule, method) for filename, rule, method in findings
                   if filename == 'NcssFixture.java' and rule in ('NcssCount', 'CognitiveComplexity'))
    expected = Counter({
        ('NcssCount', 'ncss40'): 1,
        ('NcssCount', 'ncssAndCognitive20'): 1,
        ('CognitiveComplexity', 'ncssAndCognitive20'): 1,
    })
    if ncss != expected:
        raise SystemExit(f'Unexpected NCSS and Cognitive Complexity fixture results: {ncss}')
    print('NCSS 39/40 and Cognitive Complexity 20 fixtures passed')

    if pilot in ('dense', 'all'):
        dense = Counter((filename, method) for filename, rule, method in findings
                        if rule == 'DenseStatementBlock' and filename != 'NcssFixture.java')
        expected = Counter({
            ('CrLfFixture.java', 'nine'): 1,
            ('DenseEdgeFixtures.java', 'DenseEdgeFixtures'): 1,
            ('DenseEdgeFixtures.java', 'annotatedDeclarations'): 1,
            ('DenseEdgeFixtures.java', 'textBlockIsOneStatement'): 1,
            ('DenseFixtures.java', 'nine'): 1,
            ('DenseFixtures.java', 'commentDoesNotBreak'): 1,
            ('DenseFixtures.java', 'multilineCallIsOne'): 1,
            ('DenseFixtures.java', 'nestedBlocksAreIndependent'): 1,
        })
        if dense != expected:
            raise SystemExit(f'Unexpected DenseStatementBlock fixture results: {dense}')
        fixture = Path('gradle/quality/fixtures/readability/DenseFixtures.java')
        child = next(line for line, text in enumerate(fixture.read_text().splitlines(), 1) if 'if (true) {' in text)
        locations = [int(item.attrib['beginline']) for source in root.findall('{*}file')
                     if Path(source.attrib['name']).name == fixture.name
                     for item in source.findall('{*}violation')
                     if item.attrib['rule'] == 'DenseStatementBlock'
                     and item.attrib.get('method') == 'nestedBlocksAreIndependent']
        if locations != [child]:
            raise SystemExit(f'Expected the nested block at line {child}, got {locations}')
        print('DenseStatementBlock 8/9, layout and nested block fixtures passed')

    if pilot in ('lambda', 'all'):
        fixture = Path('gradle/quality/fixtures/readability/LambdaFixture.java')
        markers = ('sixStatements = value ->', 'map(child ->', 'twoControls = value ->')
        expected = [line for line, text in enumerate(fixture.read_text().splitlines(), 1)
                    if any(marker in text for marker in markers)]
        locations = [int(item.attrib['beginline']) for source in root.findall('{*}file')
                     if Path(source.attrib['name']).name == fixture.name
                     for item in source.findall('{*}violation') if item.attrib['rule'] == 'ComplexLambdaBody']
        if sorted(locations) != expected:
            raise SystemExit(f'Expected ComplexLambdaBody at lines {expected}, got {locations}')
        print('ComplexLambdaBody 5/6, local controls and nested lambda fixtures passed')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pilot', choices=['dense', 'lambda', 'all'])
    args = parser.parse_args()
    verify(Path('build/reports/readability/fixtures.xml'), args.pilot)
