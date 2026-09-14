#!/usr/bin/env python3
"""Check OHOS trace naming conventions for OhosTrace.traceSync usage."""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
COMPOSE_DIR = ROOT / "compose"

# Legacy one-string style: OhosTrace.traceSync("FooBar") { ... }
LEGACY_SYNC_PATTERN = re.compile(
    r'OhosTrace\.traceSync\(\s*"[^"\n]+"\s*\)\s*\{',
    re.MULTILINE,
)

# New style: OhosTrace.traceSync("module", "subsystem", "event") { ... }
NEW_SYNC_PATTERN = re.compile(
    r'OhosTrace\.traceSync\(\s*"([a-z0-9_]+)"\s*,\s*"([a-z0-9_]+)"\s*,\s*"([a-z0-9_]+)"\s*\)\s*\{',
    re.MULTILINE,
)


def line_number(content: str, index: int) -> int:
    return content.count("\n", 0, index) + 1


def main() -> int:
    violations: list[str] = []
    checked_calls = 0

    for path in COMPOSE_DIR.rglob("*.kt"):
        content = path.read_text(encoding="utf-8")
        checked_calls += len(NEW_SYNC_PATTERN.findall(content))
        for match in LEGACY_SYNC_PATTERN.finditer(content):
            ln = line_number(content, match.start())
            rel = path.relative_to(ROOT)
            snippet = match.group(0).strip()
            violations.append(f"{rel}:{ln}: legacy traceSync naming -> {snippet}")

    if violations:
        print("Found OHOS trace naming violations:")
        for v in violations:
            print(f"- {v}")
        print(
            "\nUse OhosTrace.traceSync(\"module\", \"subsystem\", \"event\") "
            "instead of one-string names."
        )
        return 1

    print(f"OK: no legacy OhosTrace.traceSync names found. Checked new-style calls: {checked_calls}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
