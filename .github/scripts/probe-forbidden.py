#!/usr/bin/env python3
"""Exercise production scan selection and ownership in a disposable copy."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile


SOURCE = Path(__file__).resolve().parents[2]
REPORTS = Path('build/reports/forbidden-apis')
INVENTORY = Path('architecture-tests/build/reports/architecture/runtime-coverage.tsv')
PROBE = """package independent;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;

import io.blaster.core.internal.time.NanoClock;

final class Isolated {
    static void direct() {
        System.currentTimeMillis();
        Instant.now();
        CompletableFuture.supplyAsync(() -> 1);
        ForkJoinPool.commonPool();
        List.of(1).parallelStream();
        Thread.startVirtualThread(() -> {});
    }

    static void allowed(NanoClock clock, Executor executor, CompletionStage<Integer> stage) {
        clock.now();
        CompletableFuture.supplyAsync(() -> 1, executor).thenApplyAsync(x -> x, executor);
        stage.thenApplyAsync(x -> x, executor);
        List.of(1).stream();
    }

    static void delegate() {
        Bridge.forward();
    }

    static final class Nested {
        static void indirect() {
            System.currentTimeMillis();
            Instant.now();

            var future = CompletableFuture.completedFuture(1);
            CompletionStage<Integer> stage = future;
            future.thenApplyAsync(x -> x);
            stage.thenApplyAsync(x -> x);
        }
    }
}

final class Bridge {
    static void forward() {
        Isolated.Nested.indirect();
    }
}
"""
FALLBACK_SITE = ('io.blaster.core.internal.lifecycle.RejectedSubmission#start('
                 'Ljava/lang/Runnable;Ljava/util/concurrent/RejectedExecutionException;)V calls '
                 'java.lang.Thread$Builder#start(java.lang.Runnable)')


def run(root, *tasks, failure=None):
    result = subprocess.run([str(root / 'gradlew'), '--offline', *tasks], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if (failure is None and result.returncode) or (failure and (not result.returncode or failure not in result.stdout)):
        raise RuntimeError(result.stdout[-3000:])
    return result.stdout


def reject(root, *messages):
    output = run(root, 'checkForbiddenApis', failure=':checkForbiddenApis FAILED')
    for message in messages:
        assert message in output, output[-3000:]


def report(root, name):
    return (root / REPORTS / f'forbidden{name}Scan.txt').read_text(encoding='utf-8')


def verify(root, added):
    inventory = (root / INVENTORY).read_text(encoding='utf-8').splitlines()
    classes = sorted(row.split('\t')[1] for row in inventory if row.startswith('CLASS\t'))
    calls = [row for row in inventory if row.startswith('CALL\t')]
    assert classes and inventory[-1] == f'TOTAL\t{len(classes)}\t{len(calls)}'
    assert [c for c in classes if c.startswith('independent.')] == (
        ['independent.Bridge', 'independent.Isolated', 'independent.Isolated$Nested'] if added else [])

    for name, count in [('Clock', 4 if added else 0), ('Executor', 5 if added else 0), ('Resource', 11 + int(added))]:
        text = report(root, name)
        for label in ('Expected', 'Actual'):
            assert sorted(re.findall(f'^{label}: (.+)$', text, re.M)) == classes
        stage = root / 'build/tmp' / f'forbidden{name}Scan/classes'
        assert sorted('.'.join(p.relative_to(stage).with_suffix('').parts) for p in stage.rglob('*.class')) == classes
        assert f'Exit: {int(bool(count))}\nStatus: {"FINDINGS" if count else "CLEAN"}\n' in text
        assert re.search(rf'Scanned {len(classes)} class file\(s\).*?, {count} error\(s\)\.', text)
        assert text.count('Forbidden method invocation: ') == count
        print(f'{name}: {len(classes)} classes, {count} findings', flush=True)


def mutations(root):
    source = root / 'blaster-core/src/main/java'
    probe = source / 'independent/Isolated.java'
    probe.parent.mkdir()
    probe.write_text(PROBE, encoding='utf-8')
    control = source / 'io/blaster/core/internal/runtime/RunControl.java'
    original = control.read_text(encoding='utf-8')
    control.write_text('// Line shift\n' + original, encoding='utf-8')
    reject(root, 'clock (', 'executor (', 'resource (')
    verify(root, True)
    clock = report(root, 'Clock')
    executor = report(root, 'Executor')
    for api in ('System#currentTimeMillis()', 'Instant#now()'):
        assert clock.count(api) == 2
    for api in ('CompletableFuture#supplyAsync', 'ForkJoinPool#commonPool', 'Collection#parallelStream',
                'CompletableFuture#thenApplyAsync', 'CompletionStage#thenApplyAsync'):
        assert executor.count(api) == 1
    resources = report(root, 'Resource')
    assert resources.count('Documented owner:') == 11 and 'Ownership review: independent.Isolated#' in resources
    assert resources.count('Documented owner: ' + FALLBACK_SITE) == 1
    # Exercise the actual inventory reader before the production scope returns to normal.
    build = root / 'architecture-tests/build.gradle'
    saved = build.read_text(encoding='utf-8')
    for fault, message in [
            ("output.text = 'ERROR\\tread failed\\n'", 'Bytecode inventory failed'),
            ("output.text = output.text.replaceFirst('CALL[^\\n]+\\n', '')", 'Incomplete or duplicate'),
            ("output.text = output.text.replaceFirst('CLASS[^\\n]+\\n', '')", 'Incomplete or duplicate')]:
        build.write_text(saved + """
tasks.named('runtimeCoverageInventory') {
    doLast {
        def output = outputs.files.filter { it.name == 'runtime-coverage.tsv' }.singleFile
        """ + fault + '\n    }\n}\n', encoding='utf-8')
        run(root, 'forbiddenClockScan', failure=message)
        print(f'PASS inventory fault {fault}', flush=True)
    build.write_text(saved, encoding='utf-8')
    probe.unlink()
    run(root, 'checkForbiddenApis')
    for scope, body in [('clock', 'System.currentTimeMillis();'),
                        ('executor', 'java.util.concurrent.ForkJoinPool.commonPool();')]:
        probe.write_text('package independent;\nclass Isolated {\n    void run() {\n        '
                         + body + '\n    }\n}\n', encoding='utf-8')
        reject(root, f'{scope} (', 'Unapproved')
        probe.unlink()
        run(root, 'checkForbiddenApis')
        print(f'PASS isolated {scope}', flush=True)

    start = 'Thread.startVirtualThread(publication);'
    assert original.count(start) == 1
    moved = original.replace(start, 'launch(publication);').replace(
        '    private void forceStop()', '    private void launch(Runnable publication) {\n'
        '        ' + start + '\n    }\n\n    private void forceStop()')
    for label, changed, reviews, missing in [
            ('move', moved, 1, 1),
            ('duplicate', original.replace(start, 'Thread.startVirtualThread(() -> {});\n                ' + start), 2, 0),
            ('reference', original.replace(start,
                'java.util.function.Consumer<Runnable> launch = Thread::startVirtualThread;\n'
                '                launch.accept(publication);'), 1, 1),
            ('remove', original.replace(start, 'java.util.concurrent.CompletableFuture.runAsync(publication);'), 0, 1)]:
        control.write_text(changed, encoding='utf-8')
        reject(root, 'Resource ownership differs')
        text = report(root, 'Resource')
        assert text.count('Documented owner: ' + FALLBACK_SITE) == 1
        assert text.count('Ownership review:') == reviews and text.count('Missing ownership site:') == missing, label
        assert text.count('Documented owner:') == 10
        print(f'PASS Resource {label}', flush=True)

    control.write_text(original, encoding='utf-8')
    fallback = source / 'io/blaster/core/internal/lifecycle/RejectedSubmission.java'
    original = fallback.read_text(encoding='utf-8')
    start = 'Thread.ofPlatform().daemon().name("blaster-lifecycle-fallback").start(task);'
    assert original.count(start) == 1
    moved = original.replace(start, 'launchFallback(task);').replace(
        '    public static Executor withFallback', '    private static void launchFallback(Runnable task) {\n'
        '        ' + start + '\n    }\n\n    public static Executor withFallback')
    for label, changed, reviews, missing in [
            ('fallback move', moved, 1, 1),
            ('fallback duplicate', original.replace(start, start + '\n            ' + start), 2, 0),
            ('fallback reference', original.replace(start,
                'java.util.function.Function<Runnable, Thread> launch = '
                'Thread.ofPlatform().daemon().name("blaster-lifecycle-fallback")::start;\n'
                '            launch.apply(task);'), 1, 1),
            ('fallback target', original.replace(start, 'Thread.startVirtualThread(task);'), 1, 1),
            ('fallback remove', original.replace(start, 'task.run();'), 0, 1)]:
        fallback.write_text(changed, encoding='utf-8')
        reject(root, 'Resource ownership differs')
        text = report(root, 'Resource')
        assert 'Documented owner: ' + FALLBACK_SITE not in text, label
        assert text.count('Ownership review:') == reviews, label
        assert text.count('Missing ownership site: ' + FALLBACK_SITE) == missing, label
        assert text.count('Documented owner:') == 10, label
        print(f'PASS Resource {label}', flush=True)

    fallback.write_text(original, encoding='utf-8')
    run(root, 'clean', 'checkForbiddenApis', '--no-build-cache')
    for task in ('forbiddenClockScan', 'forbiddenExecutorScan', 'forbiddenResourceScan'):
        run(root, 'checkForbiddenApis', '-x', task, failure=f'SKIPPED {task}')
    verify(root, False)
    run(root, 'forbiddenCoverageScannerError', failure='methodMissingFromJdk25')
    print('PASS scanner error', flush=True)

    matrix = next((root / 'architecture-tests/src').rglob('ResourceMatrix.java'))
    original = matrix.read_text(encoding='utf-8')
    overload = 'new LinkedBlockingQueue<>(), factory);'
    assert original.count(overload) == 1
    matrix.write_text(original.replace(overload, 'new LinkedBlockingQueue<>(), handler);'), encoding='utf-8')
    run(root, 'forbiddenResourceMatrix', failure='Unexpected Forbidden APIs result')
    text = (root / REPORTS / 'forbiddenResourceMatrix.txt').read_text(encoding='utf-8')
    assert text.count('Forbidden method invocation: ') == 48
    matrix.write_text(original, encoding='utf-8')
    run(root, 'forbiddenResourceMatrix', 'checkForbiddenApis')
    print('PASS Resource constructor substitution', flush=True)


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Assertions must be enabled')
    with tempfile.TemporaryDirectory(prefix='blaster-forbidden-') as directory:
        checkout = Path(directory) / 'checkout'
        shutil.copytree(SOURCE, checkout, ignore=shutil.ignore_patterns('.git', '.gradle', 'build'))
        mutations(checkout)
