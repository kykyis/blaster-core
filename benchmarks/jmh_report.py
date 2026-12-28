"""Validate the action execution profile and reproduce a comparison from saved data."""

import argparse
import hashlib
import json
import math
from pathlib import Path
import statistics
import sys

BENCHMARK = 'io.blaster.core.internal.execution.ActionExecutionBenchmark.execute'
VM_FIELDS = ('jvm', 'jvmArgs', 'jdkVersion', 'vmName', 'vmVersion')
SIDES = ('before', 'after')
PASSES = ('smoke', 'throughput', 'latency', 'allocation')


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def number(value):
    return type(value) in (int, float) and math.isfinite(value) and value >= 0


def metric(data, unit, smoke=False):
    forks, iterations = (1, 1) if smoke else (3, 5)
    score, error, raw = data['score'], data['scoreError'], data['rawData']
    require(data['scoreUnit'] == unit and number(score), f'Invalid score or unit for {unit}')
    require(score > 0 or unit in ('B/op', 'MB/sec'), 'Time and throughput must be positive')
    require(smoke or number(error), f'Invalid score error for {unit}')
    require(isinstance(raw, list) and len(raw) == forks, 'Missing fork')
    require(all(isinstance(fork, list) and len(fork) == iterations and all(map(number, fork))
                for fork in raw), 'Invalid fork samples')
    samples = [value for fork in raw for value in fork]
    if unit in ('ns/op', 'ops/s'):
        require(min(samples) > 0, f'Samples must be positive for {unit}')
    require(math.isclose(score, statistics.mean(samples), rel_tol=1e-10),
            f'Inconsistent score and samples for {unit}')
    return {'score': score, 'error': None if smoke else error, 'unit': unit,
            'forkMeans': [statistics.mean(fork) for fork in raw]}


def series(side):
    values = {}
    vm = None
    for name in PASSES:
        smoke = name == 'smoke'
        average = name in ('smoke', 'latency')
        iterations = 1 if smoke else 5
        profile = {'benchmark': BENCHMARK, 'jmhVersion': '1.37', 'mode': 'avgt' if average else 'thrpt',
                   'threads': 1, 'forks': 1 if smoke else 3,
                   'warmupIterations': iterations, 'measurementIterations': iterations,
                   'warmupTime': '1 s', 'measurementTime': '1 s',
                   'warmupBatchSize': 1, 'measurementBatchSize': 1}
        remaining = {'none'} if smoke else {'none', 'http'}
        for row in read(side / (name + '.json')):
            observer = row['params']['observer']
            require(observer in remaining and row['params'] == {'observer': observer}, 'Unexpected or duplicate observer')
            remaining.remove(observer)
            for key, expected in profile.items():
                require(row[key] == expected, f'{side.name}/{name}: incompatible {key}')
            runtime = {key: row[key] for key in VM_FIELDS}
            require(runtime['jdkVersion'].split('.')[0] == '25' and (vm is None or runtime == vm),
                    'Inconsistent JDK or JVM options')
            vm = runtime
            primary = metric(row['primaryMetric'], 'ns/op' if average else 'ops/s', smoke)
            if name == 'allocation':
                for key, unit in [('gc.alloc.rate.norm', 'B/op'), ('gc.alloc.rate', 'MB/sec')]:
                    values[observer, key] = metric(row['secondaryMetrics'][key], unit)
            elif not smoke:
                values[observer, name] = primary
        require(not remaining, f'Missing observer in {name}')
    return vm, values


def delta(unit, before, after):
    change = after - before
    if unit == 'ops/s':
        return -100 * change / before, '%'
    if unit == 'ns/op':
        return 100 * change / before, '%'
    return change, unit


def comparison(directory):
    run = read(directory / 'run.json')
    checksums = read(directory / 'checksums.json')
    files = ['run.json']
    for side in SIDES:
        files += [f'{side}/{name}.json' for name in (*PASSES, 'commands')]
        files += [f'{side}/{name}.log' for name in ('jmhSmoke', 'jmh')]
    require(set(checksums) == set(files), 'Missing or unexpected evidence files')
    for path in files:
        require(hashlib.sha256((directory / path).read_bytes()).hexdigest() == checksums[path],
                f'Checksum mismatch for {path}')
    require(run['version'] == 1 and sorted(run['order']) == sorted(SIDES), 'Unsupported run manifest')
    revisions = run['revisions']
    require(revisions['before']['harness'] == revisions['after']['harness'], 'Benchmark harness mismatch')
    for side in SIDES:
        commands = read(directory / side / 'commands.json')
        wrapper = r'.\gradlew.bat' if run['host']['os'] == 'Windows' else './gradlew'
        expected = [[wrapper, '--no-daemon', '--console=plain', ':benchmarks:' + task]
                    for task in ('jmhSmoke', 'jmh')]
        require([entry['command'] for entry in commands] == expected
                and all(entry['exit'] == 0 for entry in commands), 'Incomplete or inconsistent commands')
    vm, before = series(directory / 'before')
    after_vm, after = series(directory / 'after')
    require(vm == after_vm, 'Different JVMs or flags across sides')
    rows = []
    for observer, name in sorted(before):
        a, b = before[observer, name], after[observer, name]
        change, unit = delta(a['unit'], a['score'], b['score'])
        rows.append({'observer': observer, 'metric': name, 'before': a, 'after': b,
                     'delta': change, 'deltaUnit': unit})
    return {**run, 'runtime': vm, 'rows': rows}


def markdown(data):
    rev = data['revisions']
    title = 'A/A' if rev['before']['commit'] == rev['after']['commit'] else 'Before / After'
    host = data['host']
    lines = [f'# Action execution · {title}', '', data['started'] + ' · ' + ' → '.join(data['order']),
             f"{host['os']} {host['release']} · {host['arch']} · {host['cpu']} · JDK {data['runtime']['jdkVersion']}",
             '', '[Run metadata](run.json) · [Checksums](checksums.json) · [Fork means and VM options](comparison.json)', '']
    for side in SIDES:
        lines += [f"**{side.title()}** `{rev[side]['commit']}` · tree `{rev[side]['tree']}`", '',
                  ' · '.join(f'[{file}]({side}/{file})' for file in
                            ('commands.json', 'jmhSmoke.log', 'smoke.json', 'jmh.log',
                             'throughput.json', 'latency.json', 'allocation.json')), '']
    lines += ['| Observer | Metric | Unit | Before ± error | After ± error | Delta |',
              '| --- | --- | --- | ---: | ---: | ---: |']
    for row in data['rows']:
        a, b = row['before'], row['after']
        lines.append(f"| {row['observer']} | {row['metric']} | {a['unit']} | "
                     f"{a['score']:.8g} ± {a['error']:.4g} | {b['score']:.8g} ± {b['error']:.4g} | "
                     f"{row['delta']:+.5g} {row['deltaUnit']} |")
    lines += ['', 'Positive percentages indicate slower execution. Allocation deltas are After minus Before.',
              'MB/sec depends on throughput. Use B/op for allocation cost.',
              'Three forks per case, five warmup and five measurement iterations of one second each.',
              'One synthetic action thread without network traffic. No automatic regression verdict.', '']
    return '\n'.join(lines)


def report(directory):
    data = comparison(directory)
    with (directory / 'comparison.json').open('x', encoding='utf-8') as out:
        json.dump(data, out, indent=2, allow_nan=False)
    path = directory / 'comparison.md'
    with path.open('x', encoding='utf-8') as out:
        out.write(markdown(data))
    print(f'Report: {path}', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    try:
        print(markdown(comparison(parser.parse_args().directory)), end='')
    except (OSError, KeyError, TypeError, ValueError) as error:
        sys.exit(f'Invalid measurement: {error}')
