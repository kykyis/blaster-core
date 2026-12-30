"""Prepare diagnostic-only copies of runtime classes from a checked unified patch."""

import pathlib
import re
import sys


def prepare(root, patch, destination):
    lines = patch.read_text().splitlines(keepends=True)
    position = 0
    while position < len(lines):
        if not lines[position].startswith("diff --git "):
            raise ValueError(f"Unexpected patch line: {lines[position]}")
        position += 1
        if lines[position].startswith("index "):
            position += 1
        source = lines[position].removeprefix("--- a/").rstrip("\n")
        if lines[position + 1].rstrip("\n") != f"+++ b/{source}":
            raise ValueError(f"Unexpected patch target: {source}")
        original = (root / source).read_text().splitlines(keepends=True)
        output = []
        cursor = 0
        position += 2
        while position < len(lines) and lines[position].startswith("@@ "):
            match = re.match(r"@@ -(\d+)(?:,\d+)? \+\d+(?:,\d+)? @@", lines[position])
            if not match:
                raise ValueError(f"Invalid hunk: {lines[position]}")
            start = int(match.group(1)) - 1
            output.extend(original[cursor:start])
            cursor = start
            position += 1
            while position < len(lines) and not lines[position].startswith(("diff --git ", "@@ ")):
                # Unified diffs may omit the context prefix on empty lines.
                line = lines[position]
                prefix, content = (" ", line) if line == "\n" else (line[0], line[1:])
                if prefix in " -":
                    if cursor >= len(original) or original[cursor] != content:
                        raise ValueError(f"Patch does not match {source}:{cursor + 1}")
                    cursor += 1
                if prefix in " +":
                    output.append(content)
                if prefix not in " +-":
                    raise ValueError(f"Unexpected hunk line: {lines[position]}")
                position += 1
        output.extend(original[cursor:])
        relative = pathlib.Path(source).relative_to("blaster-core/src/main/java")
        target = destination / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes("".join(output).encode("utf-8"))


if __name__ == "__main__":
    prepare(*(pathlib.Path(argument) for argument in sys.argv[1:]))
