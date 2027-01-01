"""Run smoke forks against a prepared MET-02 build, including two bad classpaths."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile


def smoke(classes, failure=None):
    command = ["./gradlew", "--offline", "-I", "benchmarks/met02/jmh.gradle", ":benchmarks:jmhSmoke"]
    result = subprocess.run(command, env=dict(os.environ, MET02_CLASSES=str(classes)),
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if failure:
        valid = result.returncode != 0 and failure in result.stdout
    else:
        expected = classes.with_suffix(".sha256").read_text().strip()
        valid = (result.returncode == 0 and result.stdout.count("MET02_ORIGIN pid=") == 1
                 and f"sha256={expected} path={classes.resolve()}" in result.stdout)
    if not valid:
        raise RuntimeError(result.stdout[-5000:])
    print(f"PASS {failure or classes.name}", flush=True)


def check(build):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        for arm in ("stock", "candidate"):
            shutil.copytree(build / arm, root / arm)
            shutil.copyfile(build / f"{arm}.sha256", root / f"{arm}.sha256")
            smoke(root / arm)
        (root / "empty").mkdir()
        smoke(root / "empty", "Wrong MET-02 class origin")
        shutil.copyfile(root / "stock.sha256", root / "candidate.sha256")
        smoke(root / "candidate", "Wrong MET-02 class digest")


if __name__ == "__main__":
    check(Path(sys.argv[1]))
