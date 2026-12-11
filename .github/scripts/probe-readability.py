#!/usr/bin/env python3
"""Verify the exact PMD rule identifiers and threshold boundaries in the fixture report."""

from collections import Counter
from pathlib import Path
import xml.etree.ElementTree as ET


def verify(report):
    root = ET.parse(report).getroot()
    findings = [(Path(source.attrib['name']).name, item.attrib['rule'], item.attrib.get('method'))
                for source in root.findall('{*}file') for item in source.findall('{*}violation')]
    ncss = Counter((rule, method) for filename, rule, method in findings if filename == 'NcssFixture.java')
    expected = Counter({
        ('NcssCount', 'ncss40'): 1,
        ('NcssCount', 'ncssAndCognitive20'): 1,
        ('CognitiveComplexity', 'ncssAndCognitive20'): 1,
    })
    if ncss != expected:
        raise SystemExit(f'Unexpected NCSS and Cognitive Complexity fixture results: {ncss}')
    print('NCSS 39/40 and Cognitive Complexity 20 fixtures passed')


if __name__ == '__main__':
    verify(Path('build/reports/readability/fixtures.xml'))
