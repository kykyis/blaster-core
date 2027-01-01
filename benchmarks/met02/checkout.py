"""Refuse to mix product changes or uncommitted inputs into the experiment."""
import subprocess

BASE = "5c2e80051d5419d30bc78d34a9c12e6e85fdfda9"


def check(base=BASE):
    def git(*args):
        return subprocess.check_output(["git", *args], text=True).strip()

    if git("status", "--porcelain", "--untracked-files=all", "--ignore-submodules=none"):
        raise ValueError("MET-02 requires a clean checkout, including untracked files")
    git("merge-base", "--is-ancestor", base, "HEAD")
    if git("diff", "--name-only", "--no-renames", base, "HEAD", "--", ".", ":(exclude)benchmarks/met02"):
        raise ValueError(f"Product or build inputs differ from MET-02 baseline {base}")


if __name__ == "__main__":
    check()
