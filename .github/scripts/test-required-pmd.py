#!/usr/bin/env python3
"""Exercise the required PMD decision in an isolated copy with cached dependencies."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def run(root, *args, expected=(), success=True):
    summary = root / 'summary.md'
    summary.write_text('', encoding='utf-8')
    result = subprocess.run(['./gradlew', '--offline', 'checkPmd', *args], cwd=root,
                            env=dict(os.environ, GITHUB_STEP_SUMMARY=str(summary)),
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    report = summary.read_text(encoding='utf-8')
    if ((result.returncode == 0) != success or any(line not in report for line in expected)
            or (not success and ':checkPmd FAILED' not in result.stdout)):
        raise SystemExit(result.stdout[-4000:] + report)
    print(report.strip(), flush=True)
    return report


def probe_blocks(root):
    source = root / 'BlockProbe.java'
    for count in (9, 8):
        statements = '        System.nanoTime();\n' * count
        source.write_text('class BlockProbe {\n    void probe() {\n' + statements + '    }\n}\n', encoding='utf-8')
        if count == 9:
            run(root, success=False, expected=['Unapproved DenseStatementBlock at BlockProbe.java'])
        else:
            run(root, expected=['### Required PMD'])
    source.unlink()


def probe_lambdas(root):
    source = root / 'LambdaProbe.java'
    for statement, limit in [('System.nanoTime();', 6), ('if (flag) {}', 2)]:
        for count in (limit, limit - 1):
            statements = f'        {statement}\n' * count
            source.write_text('class LambdaProbe {\n    boolean flag;\n    Runnable action = () -> {\n'
                              + statements + '    };\n}\n', encoding='utf-8')
            if count == limit:
                run(root, success=False, expected=['Unapproved ComplexLambdaBody at LambdaProbe.java'])
            else:
                run(root, expected=['### Required PMD'])
    source.unlink()


def probe(root):
    run(root, expected=['### Required PMD'])
    scopes = ['production', 'tests', 'starter', 'standalone', 'tooling']
    targets = {}
    for scope in scopes:
        inventory = root / 'build/reports/readability/inputs' / f'{scope}.txt'
        source = root / inventory.read_text(encoding='utf-8').splitlines()[0]
        targets[scope] = source if scope == 'starter' else source.with_name('BoundaryProbe.java')
    originals = {path: path.read_bytes() if path.exists() else b'' for path in targets.values()}

    def install(body):
        for scope, path in targets.items():
            signature = 'BoundaryProbe' if scope in ('starter', 'tests') else 'void probe'
            code = f'\nclass BoundaryProbe {{\n    {signature}(boolean flag) {{\n{body}    }}\n}}\n'
            path.write_bytes(originals[path] + code.encode())

    for rule, statement, limit in [('CognitiveComplexity', 'if (flag) {}', 20),
                                   ('NcssCount', 'System.nanoTime();', 39)]:
        def body(count):
            return ''.join(f'        {statement}\n' + ('\n' if i % 5 == 4 else '') for i in range(count))

        install(body(limit))
        failure = run(root, success=False, expected=[f'{scope} (' for scope in scopes])
        if failure.count(f'Unapproved {rule} at ') != len(scopes):
            raise SystemExit(f'Expected a {rule} failure in each scope')
        install(body(limit - 1))
        run(root, expected=['### Required PMD'])

    for path, content in originals.items():
        if content:
            path.write_bytes(content)
        else:
            path.unlink()
    probe_blocks(root)
    probe_lambdas(root)
    run(root, expected=['### Required PMD'])


def verify_checkout():
    for path in Path('gradle/quality').glob('pmd*.xml'):
        indexed = f':{path.as_posix()}'
        original = subprocess.check_output(['git', 'cat-file', 'blob', indexed])
        checkout = subprocess.check_output(['git', '-c', 'core.autocrlf=true', 'cat-file', '--filters', indexed])
        if checkout != original:
            raise SystemExit(f'Git changes approved PMD ruleset bytes on checkout: {path}')


if __name__ == '__main__':
    verify_checkout()
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        for name in subprocess.check_output(['git', 'ls-files', '-z'], text=True).split('\0'):
            if name:
                (root / name).parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(name, root / name)
        probe(root)
