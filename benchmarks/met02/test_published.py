"""Regression tests for the published MET-02 tables."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import published


class PublishedTest(unittest.TestCase):
    def test_committed_tables_match_measurements(self):
        published.check()

    def test_changed_table_cell_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            review = Path(directory)
            for name in ("README.md", "primary.jsonl", "secondary.jsonl", "memory.csv", "stop.csv"):
                (review / name).write_bytes((published.REVIEW / name).read_bytes())
            readme = review / "README.md"
            document = readme.read_text()
            self.assertIn("1,143,655", document)
            readme.write_text(document.replace("1,143,655", "1,143,656", 1))
            with patch.object(published, "REVIEW", review):
                with self.assertRaisesRegex(ValueError, "Paired Runner comparison, row 1"):
                    published.check()


if __name__ == "__main__":
    unittest.main()
