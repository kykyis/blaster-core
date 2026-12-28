"""Offline fixtures for the local JMH comparison command."""

import json
from pathlib import Path, PureWindowsPath
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import compare
import jmh_report as report


def metric(unit, score, smoke=False):
    return {'scoreUnit': unit, 'score': score, 'scoreError': 'NaN' if smoke else 0.1,
            'rawData': [[score]] if smoke else [[score] * 5 for _ in range(3)]}


def row(name, observer):
    smoke = name == 'smoke'
    average = name in ('smoke', 'latency')
    count = 1 if smoke else 5
    return {'jmhVersion': '1.37', 'benchmark': report.BENCHMARK,
            'mode': 'avgt' if average else 'thrpt', 'threads': 1, 'forks': 1 if smoke else 3,
            'jvm': '/jdk/bin/java', 'jvmArgs': [], 'jdkVersion': '25.0.4',
            'vmName': 'OpenJDK', 'vmVersion': '25.0.4', 'params': {'observer': observer},
            'warmupIterations': count, 'measurementIterations': count,
            'warmupTime': '1 s', 'measurementTime': '1 s',
            'warmupBatchSize': 1, 'measurementBatchSize': 1,
            'primaryMetric': metric('ns/op' if average else 'ops/s', 100, smoke),
            'secondaryMetrics': {'gc.alloc.rate': metric('MB/sec', 10),
                                 'gc.alloc.rate.norm': metric('B/op', 0)}}


def fixture(side, commit, wrapper='./gradlew'):
    side.mkdir()
    commands = []
    for task in ('jmhSmoke', 'jmh'):
        command = [wrapper, '--no-daemon', '--console=plain', ':benchmarks:' + task]
        commands.append({'command': command, 'exit': 0})
        (side / (task + '.log')).write_text('successful')
    compare.save(side / 'commands.json', commands)
    for name in report.PASSES:
        cases = [row(name, 'none')]
        if name != 'smoke':
            cases.append(row(name, 'http'))
        if side.name == 'after' and name == 'throughput':
            cases[0]['primaryMetric'] = metric('ops/s', 20)
        compare.save(side / (name + '.json'), cases)


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()

    def test_directions_and_zero_allocation(self):
        self.assertEqual(report.delta('ops/s', 100, 95), (5, '%'))
        self.assertEqual(report.delta('ns/op', 100, 105), (5, '%'))
        self.assertEqual(report.delta('ns/op', 100, 50), (-50, '%'))
        self.assertEqual(report.delta('B/op', 0, 8), (8, 'B/op'))
        self.assertEqual(report.delta('MB/sec', 2, 1), (-1, 'MB/sec'))

    def test_invalid_fork_measurements(self):
        for key, bad in [('score', float('nan')), ('score', -1), ('scoreError', 'NaN'),
                         ('rawData', [[1] * 5] * 2), ('rawData', [[1] * 4] * 3),
                         ('rawData', [[float('inf')] * 5] * 3), ('scoreUnit', 'MB/sec')]:
            with self.subTest(key=key):
                self.assertRaises(ValueError, report.metric, {**metric('B/op', 1), key: bad}, 'B/op')

    def test_score_matches_all_fork_samples(self):
        data = metric('ops/s', 100)
        data['rawData'] = [[1] * 5, [2] * 5, [3] * 5]
        with self.assertRaisesRegex(ValueError, 'score'):
            report.metric(data, 'ops/s')
        data['score'] = 2.000000000001
        self.assertEqual(report.metric(data, 'ops/s')['forkMeans'], [1, 2, 3])

    def test_zero_samples_only_allowed_for_allocations(self):
        for unit in ('ns/op', 'ops/s', 'B/op', 'MB/sec'):
            with self.subTest(unit=unit):
                data = metric(unit, 1)
                data['rawData'][0][:2] = [0, 2]
                if unit in ('ns/op', 'ops/s'):
                    with self.assertRaisesRegex(ValueError, 'positive'):
                        report.metric(data, unit)
                else:
                    self.assertEqual(report.metric(data, unit)['score'], 1)

    def test_profile_and_observers(self):
        side = self.root / 'before'
        fixture(side, 'a')
        path = side / 'throughput.json'
        original = report.read(path)
        for cases in (original[:1], original * 2, [original[0], row('throughput', 'unknown')]):
            path.write_text(json.dumps(cases))
            self.assertRaises(ValueError, report.series, side)
        for key, value in [('forks', 2), ('jvmArgs', ['-Xmx64m']), ('warmupIterations', 1),
                           ('jdkVersion', '21'), ('mode', 'avgt'), ('jmhVersion', '1.36')]:
            with self.subTest(key=key):
                path.write_text(json.dumps([{**original[0], key: value}, original[1]]))
                self.assertRaises(ValueError, report.series, side)
        path.write_text('broken')
        self.assertRaises(ValueError, report.series, side)

    def test_local_revisions_and_output_boundaries(self):
        self.assertRaises(subprocess.CalledProcessError, compare.revision, 'missing-blaster-revision-xyz')
        self.assertRaises(ValueError, compare.compare, 'HEAD', 'HEAD', compare.ROOT / 'build', False)
        with patch.object(compare, 'revision', side_effect=[{'harness': 'a'}, {'harness': 'b'}]):
            self.assertRaises(ValueError, compare.compare, 'a', 'b', self.root, False)

    def test_windows_manifest_round_trip(self):
        host = {'os': 'Windows', 'release': '11', 'arch': 'x64', 'cpu': 'test'}
        relative_to = Path.relative_to

        def windows_relative(path, directory):
            return PureWindowsPath(relative_to(path, directory))

        def windows_fixture(side, commit):
            fixture(side, commit, r'.\gradlew.bat')

        with patch.object(compare, 'environment', return_value=host), patch.object(
                compare, 'measure', windows_fixture), patch.object(Path, 'relative_to', windows_relative):
            compare.compare('HEAD', 'HEAD', self.root, False)
        directory, = self.root.iterdir()
        self.assertIn('before/smoke.json', report.read(directory / 'checksums.json'))
        self.assertEqual(report.comparison(directory), report.read(directory / 'comparison.json'))

    def test_reverse_order_report_and_checksum(self):
        host = {'os': 'Test', 'release': '1', 'arch': 'x64', 'cpu': 'test'}
        with patch.object(compare, 'environment', return_value=host), patch.object(compare, 'measure', fixture):
            compare.compare('HEAD', 'HEAD', self.root, True)
        directory, = self.root.iterdir()
        data = report.comparison(directory)
        self.assertEqual(data['order'], ['after', 'before'])
        self.assertEqual(len(data['rows']), 8)
        text = report.markdown(data)
        self.assertIn('A/A', text)
        self.assertIn('+80 %', text)
        self.assertEqual(text, (directory / 'comparison.md').read_text(encoding='utf-8'))
        self.assertRaises(FileExistsError, report.report, directory)
        (directory / 'after/latency.json').write_text('[]')
        self.assertRaisesRegex(ValueError, 'Checksum mismatch', report.comparison, directory)

    def test_runner_archives_partial_output_before_cleanup(self):
        order = []

        def worktree(*args):
            order.append(args[2])
            if args[2] == 'add':
                directory = Path(args[4]) / 'benchmarks/build/reports/jmh'
                directory.mkdir(parents=True)
                (directory / 'smoke.json').write_text('partial')
            else:
                self.assertEqual((self.root / 'before/smoke.json').read_text(), 'partial')
                shutil.rmtree(args[-1])

        with patch.object(compare, 'output', worktree), patch('subprocess.run') as run:
            run.return_value = subprocess.CompletedProcess(['gradlew'], 1)
            self.assertRaises(subprocess.CalledProcessError, compare.measure, self.root / 'before', 'a')
        self.assertEqual(order, ['add', 'remove'])
        self.assertEqual(report.read(self.root / 'before/commands.json')[0]['exit'], 1)

    def test_existing_evidence_is_never_overwritten(self):
        side = self.root / 'before'
        side.mkdir()
        (side / 'smoke.json').write_text('old')
        source = self.root / 'benchmarks/build/reports/jmh'
        source.mkdir(parents=True)
        (source / 'smoke.json').write_text('new')
        self.assertRaises(FileExistsError, compare.preserve, self.root, side)
        self.assertEqual((side / 'smoke.json').read_text(), 'old')

    def test_preserve_first_side_on_failure(self):
        def fail_second(side, commit):
            if side.name == 'after':
                raise ValueError('incomplete second measurement')
            fixture(side, commit)

        with patch.object(compare, 'environment', return_value={}), patch.object(compare, 'measure', fail_second):
            self.assertRaises(ValueError, compare.compare, 'HEAD', 'HEAD', self.root, False)
        directory, = self.root.iterdir()
        self.assertTrue((directory / 'before/allocation.json').exists())
        self.assertIn('incomplete second measurement', (directory / 'failure.json').read_text())
        self.assertFalse((directory / 'comparison.md').exists())


if __name__ == '__main__':
    unittest.main()
