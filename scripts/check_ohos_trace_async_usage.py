#!/usr/bin/env python3
"""Check that OHOS async trace APIs are used in real callsites."""

from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
COMPOSE_DIR = ROOT / "compose"

ASYNC_TOKENS = (
    "OhosTrace.startAsyncTrace(",
    "OhosTrace.endAsyncTrace(",
    "OhosTrace.traceAsync(",
    "OhosTrace.beginChain(",
    "OhosTrace.endChain(",
    "OhosTrace.withChain(",
)

IGNORE_SUFFIXES = (
    "compose/ui/ui/src/ohosArm64Main/kotlin/androidx/compose/ui/interop/OhosTrace.kt",
    "compose/ui/ui-util/src/ohosArm64Main/kotlin/androidx/compose/ui/util/Trace.ohosArm64.kt",
)


def main() -> int:
    callsites: list[str] = []
    for path in COMPOSE_DIR.rglob("*.kt"):
        rel = path.relative_to(ROOT).as_posix()
        if rel.endswith(IGNORE_SUFFIXES):
            continue
        content = path.read_text(encoding="utf-8")
        if any(token in content for token in ASYNC_TOKENS):
            callsites.append(rel)

    if not callsites:
        print("No OHOS async/chain trace callsites found outside facade/utility layers.")
        print("Add at least one real callsite using async or chain APIs.")
        return 1

    print("OK: found OHOS async trace callsites:")
    for c in callsites:
        print(f"- {c}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
