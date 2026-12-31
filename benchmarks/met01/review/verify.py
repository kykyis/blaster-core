"""Check Git pins and optionally the original local evidence inventory."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parent
ORIGINAL = "03e6adb3b985b11c06ca6fb62bdbf338803563a02452ba96d9152427e2fa7c26"


def check(data, expected, name):
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"Digest mismatch for {name}")


def original(archive, name):
    saved = archive / "review/original" / name
    return (saved if saved.is_file() else archive / name).read_bytes()


def verify(archive):
    pins = json.loads((ROOT / "sources.json").read_text())
    for pin in pins:
        path = pin["path"]
        if pin["kind"] == "git":
            data = subprocess.check_output(["git", "show", pin["revision"] + ":" + path],
                                           cwd=ROOT)
        elif archive:
            data = original(archive, path)
        else:
            continue
        check(data, pin["sha256"], path)
    print("Git pins verified")
    if not archive:
        print("Local evidence NOT RUN")
        return
    manifest = original(archive, "checksums.json")
    check(manifest, ORIGINAL, "original checksums.json")
    hashes = json.loads(manifest)
    for name, expected in hashes.items():
        check(original(archive, name), expected, name)
    print(f"Verified {len(hashes)} original files and archive pins")
    current = json.loads((archive / "checksums.json").read_text())
    actual = {str(p.relative_to(archive)) for p in archive.rglob("*") if p.is_file()}
    if actual != set(current) | {"checksums.json"}:
        raise ValueError("Current inventory mismatch")
    for name, expected in current.items():
        check((archive / name).read_bytes(), expected, name)
    print(f"Verified {len(current)} current files")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", type=Path)
    verify(parser.parse_args().archive)
