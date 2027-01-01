"""Exercise the preparation guard in a private Git repository."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import checkout


class CheckoutTest(unittest.TestCase):
    def test_only_committed_harness_changes_allowed(self):
        def git(*args):
            return subprocess.check_output(["git", "-c", "user.name=Test", "-c", "user.email=test@example.org",
                                            "-c", "commit.gpgSign=false", "-c", "core.hooksPath=/dev/null",
                                            *args], text=True).strip()

        with tempfile.TemporaryDirectory() as root:
            self.check_repository(root, git)

    def check_repository(self, root, git):
        original = Path.cwd()
        try:
            os.chdir(root)
            git("init", "-q")
            product = Path("product")
            product.write_text("original")
            git("add", ".")
            git("commit", "-qm", "base")
            base = git("rev-parse", "HEAD")
            harness = Path("benchmarks/met02")
            harness.mkdir(parents=True)
            (harness / "probe").write_text("new")
            with self.assertRaisesRegex(ValueError, "clean"):
                checkout.check(base)
            git("add", ".")
            git("commit", "-qm", "experiment")
            checkout.check(base)
            product.write_text("other")
            with self.assertRaisesRegex(ValueError, "clean"):
                checkout.check(base)
            git("commit", "-qam", "different product")
            with self.assertRaisesRegex(ValueError, "baseline"):
                checkout.check(base)
        finally:
            os.chdir(original)
