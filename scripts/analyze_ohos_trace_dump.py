#!/usr/bin/env python3
"""
Analyze a text trace dump for CMP-prefixed HiTrace markers.

This script is intentionally format-tolerant: hitrace/ftrace dumps vary by OS version
and capture mode. It extracts CMP-prefixed marker tokens (from `CMP/` until whitespace
or `|`) and optional counter values, and optionally estimates slice durations when classic
systrace B/E markers are present.
"""

from __future__ import annotations

import argparse
import re
import sys
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable


# Any CMP-prefixed marker token in a text dump (may include extra path segments or suffixes).
# Stop at whitespace or systrace field separators.
CMP_NAME_RE = re.compile(r"CMP/[^\s|]+", re.IGNORECASE)

# Systrace-style slice markers (when present in dump): ...|B|pid|name  /  ...|E|pid|
SYSTRACE_B_RE = re.compile(r"\|B\|(\d+)\|([^|\n]+)")
SYSTRACE_E_RE = re.compile(r"\|E\|(\d+)\|")

# Counter-like tail: ...|C|pid|name|value  (Android systrace; may or may not appear)
SYSTRACE_C_RE = re.compile(r"\|C\|(\d+)\|([^|\n]+)\|(-?\d+)")

# Common ftrace text prefix: "  12345.678901: ..." (seconds)
FTRACE_TS_RE = re.compile(r"(?:^|\s)([0-9]+\.[0-9]{3,})\s*:")


@dataclass
class SliceOpen:
    name: str
    line_no: int
    ts: float | None


def iter_lines(path: Path) -> Iterable[tuple[int, str]]:
    with path.open(encoding="utf-8", errors="replace") as f:
        for i, line in enumerate(f, start=1):
            yield i, line.rstrip("\n")


def extract_cmp_names(line: str) -> list[str]:
    return list(dict.fromkeys(m.group(0) for m in CMP_NAME_RE.finditer(line)))


def parse_ftrace_ts(line: str) -> float | None:
    m = FTRACE_TS_RE.search(line)
    if not m:
        return None
    return float(m.group(1))


def main() -> int:
    ap = argparse.ArgumentParser(description="Analyze OHOS trace dump for CMP/* markers.")
    ap.add_argument("dump", type=Path, help="Path to trace dump text file")
    ap.add_argument(
        "--top",
        type=int,
        default=40,
        help="How many top CMP names to print (default: 40)",
    )
    ap.add_argument(
        "--prefix",
        type=str,
        default="",
        help="Only count CMP names starting with this prefix (e.g. CMP/ui/)",
    )
    ap.add_argument(
        "--slow",
        type=int,
        default=20,
        help="How many slowest CMP B/E slices to print when timestamps exist (default: 20)",
    )
    args = ap.parse_args()

    if not args.dump.is_file():
        print(f"ERROR: not a file: {args.dump}", file=sys.stderr)
        return 2

    name_hits: Counter[str] = Counter()
    examples: dict[str, str] = {}

    counter_hits: Counter[str] = Counter()
    counter_examples: dict[str, str] = {}

    stacks: dict[int, list[SliceOpen]] = defaultdict(list)
    cmp_slice_durations: list[tuple[float, str, int, int]] = []
    # (duration_ms, name, begin_line, end_line)

    prefix = args.prefix

    for line_no, line in iter_lines(args.dump):
        ts = parse_ftrace_ts(line)

        if "CMP/" in line:
            for name in extract_cmp_names(line):
                if prefix and not name.startswith(prefix):
                    continue
                name_hits[name] += 1
                examples.setdefault(name, f"L{line_no}: {line[:240]}")

        m_c = SYSTRACE_C_RE.search(line)
        if m_c:
            cname = m_c.group(2)
            if cname.startswith("CMP/"):
                if prefix and not cname.startswith(prefix):
                    continue
                key = f"{cname} = {m_c.group(3)}"
                counter_hits[key] += 1
                counter_examples.setdefault(key, f"L{line_no}: {line[:240]}")

        m_b = SYSTRACE_B_RE.search(line)
        if m_b:
            pid = int(m_b.group(1))
            sname = m_b.group(2)
            stacks[pid].append(SliceOpen(name=sname, line_no=line_no, ts=ts))

        m_e = SYSTRACE_E_RE.search(line)
        if m_e:
            pid = int(m_e.group(1))
            stack = stacks.get(pid)
            if stack:
                opened = stack.pop()
                if opened.name.startswith("CMP/"):
                    if prefix and not opened.name.startswith(prefix):
                        continue
                    if opened.ts is not None and ts is not None:
                        dur_ms = (ts - opened.ts) * 1000.0
                        if dur_ms >= 0:
                            cmp_slice_durations.append(
                                (dur_ms, opened.name, opened.line_no, line_no)
                            )

    print(f"File: {args.dump}")
    print(f"CMP name occurrences (unique names): {len(name_hits)}")
    if prefix:
        print(f"Filter prefix: {prefix!r}")
    print()

    print(f"Top {args.top} CMP names by hit count:")
    for name, cnt in name_hits.most_common(args.top):
        ex = examples.get(name, "")
        print(f"  {cnt:6d}  {name}")
        if ex:
            print(f"          {ex}")

    if counter_hits:
        print()
        print("Counter-like markers (best-effort, |C|...|name|value|):")
        for key, cnt in counter_hits.most_common(min(30, len(counter_hits))):
            ex = counter_examples.get(key, "")
            print(f"  {cnt:6d}  {key}")
            if ex:
                print(f"          {ex}")
    else:
        print()
        print("No |C|... counter lines detected (dump may not include this format).")
        print("You can still grep counters by name, e.g.: rg 'CMP/.+:count' dump.txt")

    if cmp_slice_durations:
        cmp_slice_durations.sort(reverse=True, key=lambda t: t[0])
        print()
        print(f"Slowest {args.slow} CMP slices from B/E pairs (requires ftrace timestamps):")
        for dur_ms, name, b_ln, e_ln in cmp_slice_durations[: args.slow]:
            print(f"  {dur_ms:8.3f} ms  {name}  (B L{b_ln} -> E L{e_ln})")
    else:
        print()
        print("No CMP B/E durations computed (missing systrace B/E markers or timestamps).")

    print()
    print("Tips:")
    print("  - rg 'CMP/ui/input_pointer' dump.txt")
    print("  - rg 'CMP/ui/text_input' dump.txt")
    print("  - rg 'long_frame' dump.txt")
    print("  - If your dump is binary/perfetto, export to text first or use perfetto UI.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
