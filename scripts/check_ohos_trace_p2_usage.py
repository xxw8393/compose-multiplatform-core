#!/usr/bin/env python3
"""Check P2 trace APIs are used in real OHOS callsites."""

from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
COMPOSE_DIR = ROOT / "compose"

P2_TOKENS = (
    "OhosTrace.tracePoint(",
    "OhosTrace.beginChain(",
    "OhosTrace.endChain(",
    "OhosTrace.withChain(",
)

IGNORE_SUFFIXES = (
    "compose/ui/ui/src/ohosArm64Main/kotlin/androidx/compose/ui/interop/OhosTrace.kt",
    "compose/ui/ui-util/src/ohosArm64Main/kotlin/androidx/compose/ui/util/Trace.ohosArm64.kt",
)


def main() -> int:
    hits: list[str] = []
    for path in COMPOSE_DIR.rglob("*.kt"):
        rel = path.relative_to(ROOT).as_posix()
        if rel.endswith(IGNORE_SUFFIXES):
            continue
        content = path.read_text(encoding="utf-8")
        if any(token in content for token in P2_TOKENS):
            hits.append(rel)

    if not hits:
        print("No P2 trace API usage found outside facade/utility layers.")
        print("Add at least one real callsite using tracePoint/beginChain/endChain/withChain.")
        return 1

    print("OK: found P2 trace API usage:")
    for h in hits:
        print(f"- {h}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
