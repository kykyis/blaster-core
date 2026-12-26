"""Exercise Gradle output guards in a disposable copy of the tracked checkout."""

import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory


def gradle(root, tasks, rejected=None):
    wrapper = 'gradlew.bat' if os.name == 'nt' else 'gradlew'
    result = subprocess.run([str(root / wrapper), '--console=plain', '--stacktrace', *tasks], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors='replace')
    if rejected is None:
        if result.returncode:
            raise RuntimeError(result.stdout)
    elif not result.returncode or f'Unsafe diagnostic path: {rejected}' not in result.stdout:
        raise RuntimeError(f'Expected rejection of {rejected}\n{result.stdout}')


def probe(root, target, tasks, relative, directory):
    link = root / relative
    link.parent.mkdir(parents=True, exist_ok=True)
    marker = target / (relative.name if not directory else 'sentinel')
    marker.write_bytes(b'unchanged')
    if os.name == 'nt':
        subprocess.run(['cmd', '/c', 'mklink', '/J', str(link), str(target)], check=True)
    else:
        link.symlink_to(target if directory else marker, target_is_directory=directory)
    try:
        gradle(root, tasks, link)
        if list(target.iterdir()) != [marker] or marker.read_bytes() != b'unchanged':
            raise AssertionError(f'Changed target of {relative}')
        print(f'PASS {tasks[0]} rejected {relative} and preserved the target', flush=True)
    finally:
        if os.name == 'nt':
            os.rmdir(link)
        else:
            link.unlink()
        marker.unlink()


def verify(root, target):
    inventory = Path('build/reports/readability/inputs')
    probe(root, target, ['readabilityInputs'], inventory, True)
    tasks = [
        (['readabilityReport', '-x', 'compileReadabilityRules'], Path('build'), 'readabilityReport'),
        (['compileReadabilityRules'], Path('build'), 'compileReadabilityRules'),
        ([':blaster-api:compileDiagnosticJava'], Path('blaster-api/build'), 'compileDiagnosticJava'),
    ]
    for command, build, name in tasks:
        folder = build / 'diagnostic-review'
        if build.parent != Path('.'):
            probe(root, target, command, build, True)
        probe(root, target, command, folder, True)
    # File symlinks require special privileges on Windows. Junctions apply to directories.
    if os.name != 'nt':
        for command, build, name in tasks:
            probe(root, target, command, build / 'diagnostic-review' / f'{name}.json', False)
    for _ in range(2):
        gradle(root, ['readabilityReport', ':blaster-api:compileDiagnosticJava'])
    for _, build, name in tasks:
        if not (root / build / 'diagnostic-review' / f'{name}.json').stat().st_size:
            raise AssertionError(f'Empty receipt for {name}')
    print('PASS normal and repeated Gradle execution')


if __name__ == '__main__':
    with TemporaryDirectory() as work, TemporaryDirectory() as destination:
        checkout = Path(work).resolve()
        for filename in subprocess.check_output(['git', 'ls-files', '-z']).decode().split('\0'):
            if filename:
                path = checkout / filename
                path.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(filename, path)
        (checkout / 'gradlew').chmod(0o755)
        verify(checkout, Path(destination).resolve())
