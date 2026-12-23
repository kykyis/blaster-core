#!/usr/bin/env bash
# Measure advisory diagnostics without uploading or retaining logs.
set -euo pipefail
cd "$(dirname "$0")/../.."

exec python3 - "$@" <<'PY'
import argparse
import os
import re
import signal
import subprocess
import tempfile
import time
from pathlib import Path


def tree_rss_kib(root_pid):
    """Sum the current RSS of the Gradle process and its descendants."""
    try:
        output = subprocess.check_output(
            ['ps', '-axo', 'pid=,ppid=,rss='], text=True, stderr=subprocess.DEVNULL, timeout=5
        )
        processes = {}
        for line in output.splitlines():
            pid, parent, rss = map(int, line.split())
            processes[pid] = (parent, rss)
    except (OSError, ValueError, subprocess.SubprocessError):
        return None
    if root_pid not in processes:
        return None
    children = {}
    for pid, (parent, _) in processes.items():
        children.setdefault(parent, []).append(pid)
    pending = [root_pid]
    seen = set()
    total = 0
    while pending:
        pid = pending.pop()
        if pid in seen:
            continue
        seen.add(pid)
        total += processes[pid][1]
        pending.extend(children.get(pid, []))
    return total


def evidence(log_path):
    counts = dict(downloads=0, http=0, cached=0, up_to_date=0, from_cache=0)
    with log_path.open(encoding='utf-8', errors='replace') as log:
        for line in log:
            counts['downloads'] += bool(re.search(r'\bDownloading https?://', line))
            counts['http'] += bool(re.search(r'\bHTTP (?:HEAD|GET|POST)\b', line))
            counts['cached'] += bool(re.search(r'\bCached resource\b', line))
            counts['up_to_date'] += bool(re.search(r'^> Task .+ UP-TO-DATE\s*$', line))
            counts['from_cache'] += bool(re.search(r'^> Task .+ FROM-CACHE\s*$', line))
    return counts


def stop_process(process):
    if process.poll() is None:
        os.killpg(process.pid, signal.SIGTERM)
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            process.wait()


def measure(profile, directory):
    command = ['./gradlew', '--no-daemon', '-PreadabilityPilot=all']
    if profile == 'production':
        command.append('-PdiagnosticsPmd=production')
    if profile == 'review-fresh' or profile.startswith('review-fresh-'):
        command.append('-PfreshDiagnosticReview=true')
    is_review = profile == 'review' or profile.startswith('review-')
    command.extend(['reviewDiagnostics' if is_review else 'diagnostics', '--info'])
    log_path = directory / f'{profile}.log'
    summary_path = directory / f'{profile}.md'
    environment = os.environ.copy()
    environment['GITHUB_STEP_SUMMARY'] = str(summary_path)
    print(f'Measuring {profile} diagnostics', flush=True)
    peak_rss = None
    samples = 0
    with log_path.open('wb') as log:
        start = time.monotonic()
        process = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT,
                                   env=environment, start_new_session=True)
        try:
            while process.poll() is None:
                rss = tree_rss_kib(process.pid)
                if rss is not None:
                    samples += 1
                    peak_rss = max(peak_rss or 0, rss)
                try:
                    process.wait(timeout=0.25)
                except subprocess.TimeoutExpired:
                    pass
        finally:
            stop_process(process)
        elapsed = time.monotonic() - start
    summary_bytes = summary_path.stat().st_size if summary_path.exists() else None
    if process.returncode or not summary_bytes:
        print('\n'.join(log_path.read_text(errors='replace').splitlines()[-25:]), flush=True)
    return process.returncode, elapsed, peak_rss, samples, summary_bytes, evidence(log_path)


def interrupt(signum, frame):
    raise KeyboardInterrupt


def main():
    parser = argparse.ArgumentParser(prog='.github/scripts/measure-diagnostics.sh',
                                     description='Measure preliminary advisory diagnostic costs.')
    parser.add_argument('mode', nargs='?', default='compare',
                        choices=['compare', 'production', 'all', 'review', 'review-fresh'],
                        help='compare runs production, all, then three fresh/warm review pairs')
    args = parser.parse_args()
    profiles = ['production', 'all'] + [
        profile for pair in range(1, 4) for profile in (f'review-fresh-{pair}', f'review-warm-{pair}')
    ] if args.mode == 'compare' else [args.mode]
    signal.signal(signal.SIGTERM, interrupt)
    rows = []
    failed = False
    try:
        with tempfile.TemporaryDirectory(prefix='blaster-diagnostics-') as temporary:
            for profile in profiles:
                code, elapsed, rss, samples, size, counts = measure(profile, Path(temporary))
                failed |= code != 0 or not size
                status = f'FAIL (exit {code})' if code != 0 else 'PASS' if size else 'FAIL (summary missing)'
                memory = f'{rss / 1024:.1f} MiB ({samples} samples)' if rss is not None else 'unavailable'
                size_text = str(size) if size is not None else 'missing'
                rows.append(f"| {profile} | {status} | {elapsed:.2f} | {memory} | {size_text} | "
                            f"{counts['downloads']} / {counts['http']} | {counts['cached']} | "
                            f"{counts['up_to_date']} / {counts['from_cache']} |")
    except KeyboardInterrupt:
        print('Measurement interrupted; temporary logs removed.', flush=True)
        return 130
    summary = '\n'.join([
        '### Diagnostic cost measurement', '',
        '| Profile | Result | Seconds | Sampled peak tree RSS | Summary bytes | '
        'Download / HTTP log lines | Cached-resource lines | Up-to-date / from-cache tasks |',
        '| --- | --- | ---: | --- | ---: | ---: | ---: | ---: |', *rows, '',
        'Compare runs production and all, then three sequential fresh/warm review pairs on the same runner '
        'and checkout. Each fresh review forces analyzer scans, and each following warm review reuses '
        'eligible local reports. Gradle and dependency caches may be warm, so order '
        'and prior runs can affect results. Use individual modes to repeat in a different order.',
        'RSS is sampled with ps and sums resident memory across the Gradle process tree. Shared pages '
        'may be counted more than once, and short peaks may be missed.',
        'Gradle --info log lines are evidence of observed cache and network activity, not complete '
        'network accounting or transferred byte counts. Temporary logs are removed after the run.',
        'Reproduce with `bash .github/scripts/measure-diagnostics.sh compare`.', '',
    ])
    print(summary, flush=True)
    if path := os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(path, 'a', encoding='utf-8') as output:
            output.write(summary)
    return int(failed)


if __name__ == '__main__':
    raise SystemExit(main())
PY
