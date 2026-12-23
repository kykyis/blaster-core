"""Audit exact PMD matches independently of historical comparison."""

from collections import Counter
from datetime import date, datetime, timezone
from pathlib import Path

from diagnostic_pmd import ReportError, sha256


def approved_sites(config, scope, metadata):
    """A changed analyzer or fixture requires a fresh review."""
    for field in ('version', 'sourceRulesetSha256', 'pilotInputs'):
        if config[field] != metadata[field]:
            raise ReportError(f'PMD approvals need review after a change to {field}')
    if metadata['rulesetSha256'] != config['sourceRulesetSha256']:
        raise ReportError('PMD approvals require the reviewed thresholds')

    sites = set()
    for group in config['groups']:
        if group['scope'] != scope:
            continue
        path = group['path']
        if not all(group[field].strip() for field in ('owner', 'reason', 'expiresOn')):
            raise ReportError(f'Incomplete PMD approval for {path}')
        if 'expiresAt' in group and date.fromisoformat(group['expiresAt']) <= datetime.now(timezone.utc).date():
            raise ReportError(f'Expired PMD approval for {path}')
        if scope == 'tooling' and sha256(Path(path)) != group['sha256']:
            raise ReportError(f'Fixture changed, review PMD approvals for {path}')
        for site in group['sites']:
            key = (site['rule'], group['module'], path, site['type'], site['symbol'])
            if key in sites:
                raise ReportError(f'Duplicate PMD approval for {key}')
            sites.add(key)
    return sites


def audit(config, scope, data, *, require_clean=False, rules=None):
    metadata, findings, ambiguous = data
    sites = approved_sites(config, scope, metadata)
    if rules is not None:
        sites = {key for key in sites if key[0] in rules}
    counts = Counter(key for key, _ in findings)
    for key in sorted(sites):
        if counts[key] != 1:
            raise ReportError(f'Expected exactly one approved {key}, found {counts[key]}')
    if require_clean:
        if ambiguous:
            raise ReportError(f'Ambiguous PMD identity: {ambiguous[0]}')
        for key, location in findings:
            if key not in sites:
                raise ReportError(f'Unapproved {key[0]} at {location}: {key[-1]}')
    return len(sites), len(findings) + len(ambiguous) - len(sites)
