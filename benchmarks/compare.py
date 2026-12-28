#!/usr/bin/env python3
"""Measure two trusted local revisions without modifying the current checkout."""

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
PASSES = ('smoke', 'throughput', 'latency', 'allocation')


def utc():
    return datetime.now(timezone.utc).isoformat()


def output(*args):
    return subprocess.check_output(args, cwd=ROOT, text=True, stderr=subprocess.STDOUT).strip()


def revision(ref):
    commit = output('git', 'rev-parse', '--verify', '--end-of-options', ref + '^{commit}')
    harness = {}
    for path in ('benchmarks/build.gradle', 'blaster-core/build.gradle', 'blaster-core/src/jmh',
                 'build.gradle', 'settings.gradle', 'gradle.properties', 'gradle', 'gradlew', 'gradlew.bat'):
        harness[path] = output('git', 'rev-parse', '--verify', commit + ':' + path)
    return {'commit': commit, 'tree': output('git', 'rev-parse', commit + '^{tree}'), 'harness': harness}


def checksum(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def save(path, data):
    with path.open('x', encoding='utf-8') as stream:
        json.dump(data, stream, indent=2, allow_nan=False)
        stream.write('\n')


def environment():
    java = Path(os.environ['JAVA_HOME']).resolve() / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
    version = output(str(java), '-version')
    if not re.search(r'version "25[."]', version):
        raise ValueError('JAVA_HOME must point to JDK 25')
    host = {'os': platform.system(), 'release': platform.release(), 'arch': platform.machine(),
            'cpu': platform.processor(), 'java': str(java), 'version': version}
    if sys.platform == 'darwin':
        host['cpu'] = output('sysctl', '-n', 'machdep.cpu.brand_string')
        host['power'] = output('pmset', '-g', 'batt').splitlines()[0]
    return host


def preserve(work, side):
    reports = work / 'benchmarks/build/reports/jmh'
    if not reports.exists():
        return
    for source in reports.rglob('*.json'):
        if source.name not in {name + '.json' for name in PASSES}:
            continue
        target = side / source.name
        with source.open('rb') as original, target.open('xb') as copy:
            shutil.copyfileobj(original, copy)
        if checksum(source) != checksum(target):
            raise OSError(f'Copy verification failed for {source}')


def measure(side, commit):
    side.mkdir()
    parent = Path(tempfile.mkdtemp(prefix='blaster-jmh-'))
    work = parent / 'checkout'
    print(f'{side.name}: {commit} in {work}', flush=True)
    try:
        output('git', 'worktree', 'add', '--detach', str(work), commit)
    except BaseException:
        if not work.exists():
            parent.rmdir()
        raise
    commands = []
    try:
        for task in ('jmhSmoke', 'jmh'):
            command = [r'.\gradlew.bat' if os.name == 'nt' else './gradlew', '--no-daemon',
                       '--console=plain', ':benchmarks:' + task]
            entry = {'command': command, 'start': utc()}
            commands.append(entry)
            with (side / (task + '.log')).open('xb') as log:
                result = subprocess.run(command, cwd=work, stdout=log, stderr=subprocess.STDOUT)
            entry.update(end=utc(), exit=result.returncode)
            result.check_returncode()
    finally:
        try:
            save(side / 'commands.json', commands)
            preserve(work, side)
        except BaseException:
            print(f'Could not archive results. Retained worktree at {work}', file=sys.stderr)
            raise
        output('git', 'worktree', 'remove', '--force', str(work))
        parent.rmdir()


def compare(before, after, results, reverse):
    revisions = {'before': revision(before), 'after': revision(after)}
    if revisions['before']['harness'] != revisions['after']['harness']:
        raise ValueError('Different benchmark sources or Gradle profiles')
    root = results.expanduser().resolve()
    if root == ROOT or ROOT in root.parents:
        raise ValueError('Choose a results directory outside the source checkout')
    host = environment()
    root.mkdir(exist_ok=True, parents=True)
    order = ['after', 'before'] if reverse else ['before', 'after']
    directory = Path(tempfile.mkdtemp(dir=root, prefix=datetime.now(timezone.utc).strftime('jmh-%Y%m%dT%H%M%SZ-')))
    print(f'Results: {directory}', flush=True)
    save(directory / 'run.json', {'version': 1, 'started': utc(), 'host': host,
                                  'order': order, 'revisions': revisions})
    try:
        for name in order:
            measure(directory / name, revisions[name]['commit'])
        if environment() != host:
            raise ValueError('Host, JDK or power source changed during measurement')
        save(directory / 'checksums.json', {path.relative_to(directory).as_posix(): checksum(path)
                                           for path in sorted(directory.rglob('*')) if path.is_file()})
        from jmh_report import report
        report(directory)
    except BaseException as error:
        save(directory / 'failure.json', {'time': utc(), 'reason': str(error)})
        raise


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('before')
    parser.add_argument('after')
    parser.add_argument('results', type=Path)
    parser.add_argument('--reverse', action='store_true')
    args = parser.parse_args()
    try:
        compare(args.before, args.after, args.results, args.reverse)
    except (OSError, KeyError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(f'Comparison failed: {error}')
