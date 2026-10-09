#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""KN gate: build, run, and native execution probe for Kotlin/Native test.kexe modules."""

from __future__ import annotations

import re
import time
from typing import List

from ohos_test_common import (
    HAP_RUNTIME_GATE,
    KN_BUILD_GATE,
    REMOTE_BASE,
    ReportedGateError,
    ROOT_DIR,
    GateError,
    hdc_command,
    log,
    module_to_gradle_path,
    module_to_out_path,
    redact_sensitive_text,
    run_streaming,
)
from ohos_test_report import OhosTestCaseResult

_KN_TEST_LD_LIBRARY_PATH = (
    "/system/lib64/platformsdk:/system/lib64/ndk:/system/lib64/module:/system/lib64"
)
_KN_PID_MARKER = "KN_PID="
_KN_RC_MARKER = "KN_RC="
_KN_HILOG_CONTEXT_LINES = 20
_KN_HILOG_CONTEXT_CHARS = 2000
_KN_STDOUT_CONTEXT_CHARS = 2000
# Whole-line parsers. Any line carrying the prefix must match the strict
# pattern; malformed prefix lines raise ValueError. Repeated identical values
# are accepted; conflicting values raise ValueError.
_KN_PID_RE = re.compile(r"^\s*KN_PID=(\d+)\s*$")
_KN_RC_RE = re.compile(r"^\s*KN_RC=([+-]?\d+)\s*$")
# Konan test runner summary: real `hilog -x -T Konan_main -P <pid>` lines carry a
# time/PID/tag metadata prefix, so only the line TAIL payload must be strictly
# `finished: <N> tests, <M> failed` (the prefix is arbitrary). Any line carrying
# `finished:` whose tail payload is malformed still fails.
_KONAN_SUMMARY_RE = re.compile(
    r"finished:\s*(\d+)\s+tests\s*,\s*(\d+)\s+failed\s*$"
)

# GoogleTest final summary. Only the FINAL `[==========] N tests from S
# test cases ran. (...)` line is the authoritative total; the leading
# `Running` preamble is ignored (it lacks ` ran.`). A candidate line that
# carries the total markers and ` ran.` but fails the strict total regex
# raises ValueError (malformed final total). After the total,
# `[ PASSED ] P tests.` is required; `[ SKIPPED ] K tests, listed below:`
# and `[ FAILED ] F tests, listed below:` are optional count lines
# defaulting to 0. Each category must be internally consistent (repeats OK;
# conflict -> ValueError) and P+K+F == N. Bracket inner spacing is variable
# (GTest emits `[  PASSED  ]`); `test`/`tests` and `test case`/`test cases`
# are both accepted.
_GTEST_TOTAL_RE = re.compile(
    r"^\s*\[\s*=+\s*\]\s+(\d+)\s+tests?\s+from\s+\d+\s+test\s+cases?\s+ran\.\s*\([^)]*\)\s*$"
)
# Total-candidate detector: a `[==========]` line carrying the final-total
# shape (`from` ... ` ran.` ... `(...)`). If a candidate does NOT match
# the strict total regex it is a malformed final total -> ValueError. The
# `Running` preamble has no ` ran.` / `(...)`, so it never qualifies as a
# candidate and is simply ignored.
_GTEST_TOTAL_CANDIDATE_RE = re.compile(
    r"^\s*\[\s*=+\s*\].*\bfrom\b.*\sran\.\s*\([^)]*\)\s*$"
)
_GTEST_PASSED_RE = re.compile(
    r"^\s*\[\s*PASSED\s*\]\s+(\d+)\s+tests?\.\s*$"
)
_GTEST_SKIPPED_COUNT_RE = re.compile(
    r"^\s*\[\s*SKIPPED\s*\]\s+(\d+)\s+tests?,\s*listed below:\s*$"
)
_GTEST_FAILED_COUNT_RE = re.compile(
    r"^\s*\[\s*FAILED\s*\]\s+(\d+)\s+tests?,\s*listed below:\s*$"
)
# Per-test markers in the run body. The RUN open marker starts each test; the
# FAILED result line `[  FAILED  ] Name (N ms)` marks an inline failure.
_GTEST_RUN_OPEN_RE = re.compile(r"^\s*\[\s*RUN\b.*$")
_GTEST_FAILED_RESULT_RE = re.compile(
    r"^\s*\[\s*FAILED\s*\]\s+\S.*?\s+\(\d+\s*ms\)\s*$"
)
# The final FAILED listing header has the same shape as the FAILED count line.
_GTEST_FAILED_LIST_HEADER_RE = _GTEST_FAILED_COUNT_RE
# A single failed-test name line in the final FAILED listing:
# `[  FAILED  ] Foo.Bar` (no trailing `(N ms)`). Captures any non-empty name;
# the inline result line `[  FAILED  ] Name (N ms)` is excluded explicitly in
# the loop (it carries a trailing `(N ms)`).
_GTEST_FAILED_NAME_RE = re.compile(
    r"^\s*\[\s*FAILED\s*\]\s+(\S.*?)\s*$"
)


def build_kn_gate(args) -> None:
    log(f"{KN_BUILD_GATE}: building Kotlin/Native test.kexe modules")
    tasks = []
    for module in args.kn_modules:
        module = module.strip()
        if module:
            tasks.append(f"{module_to_gradle_path(module)}:linkDebugTestOhosArm64")
    if not tasks:
        raise GateError(f"{KN_BUILD_GATE} module list is empty")

    run_streaming(
        [
            str(ROOT_DIR / "gradlew"),
            *tasks,
            f"-Pcompose.ohos.test.rendererbackend={args.renderer_backend}",
            *args.gradle_arg,
        ],
        cwd=ROOT_DIR,
    )
    # After the streaming build finishes (or raises), assert every requested module
    # actually produced a test.kexe so a silent no-op cannot masquerade as success.
    for module in args.kn_modules:
        test_binary = module_to_out_path(module.strip())
        if not test_binary.is_file():
            raise GateError(f"{KN_BUILD_GATE} test binary not found: {test_binary}")


def run_kn_gate(serial: str, args) -> List[OhosTestCaseResult]:
    log(f"{KN_BUILD_GATE}: running Kotlin/Native test.kexe modules on device <DEVICE>")
    probe_kn_native_execution(serial)
    results: List[OhosTestCaseResult] = []
    for module in args.kn_modules:
        module = module.strip()
        start_time = time.time()
        # Per-module locals: reset every iteration so a later module never
        # reuses an earlier module's hilog/summary/parsed counts. run_output
        # is reset here so an exception path that falls into the generic
        # `except Exception` handler can always reference it safely.
        hilog = ""
        run_output = ""
        summary: tuple[int, int] | None = None
        executed: int | None = None
        failed: int | None = None
        try:
            test_binary = module_to_out_path(module)
            if not test_binary.is_file():
                raise GateError(f"{KN_BUILD_GATE} test binary not found: {test_binary}")
            remote_dir = f"{REMOTE_BASE}/{module.replace('/', '_')}"
            log(f"{KN_BUILD_GATE}: running {module}")
            # Fixed directory: only mkdir -p and overwrite by send (never rm/rmdir) so
            # the on-device footprint stays bounded without deleting anything.
            hdc_command(serial, "shell", f"mkdir -p '{remote_dir}'")
            hdc_command(serial, "file", "send", str(test_binary), f"{remote_dir}/test.kexe")
            hdc_command(serial, "shell", f"chmod +x '{remote_dir}/test.kexe'")
            # Run the test, capture the shell PID and the real exit rc via markers
            # printed to stdout. The inner sh -c script is single-quoted so $!/$? are
            # evaluated by the inner shell (not pre-expanded by the outer remote shell).
            # The PID scopes the subsequent hilog read to THIS run only; the rc is the
            # authoritative pass/fail signal.
            inner_script = (
                "./test.kexe & echo KN_PID=$!; wait $!; echo KN_RC=$?"
            )
            run_output = hdc_command(
                serial,
                "shell",
                (
                    f"cd '{remote_dir}' && "
                    f"LD_LIBRARY_PATH={_KN_TEST_LD_LIBRARY_PATH} "
                    f"sh -c '{inner_script}'"
                ),
                capture=True,
                check=False,
            ).stdout
            pid = _parse_pid(run_output)
            rc = _parse_rc(run_output)
            if pid is None:
                raise GateError(
                    f"{KN_BUILD_GATE} could not capture the test process PID for {module} "
                    f"(marker missing or non-numeric)\n"
                    f"remote stdout:\n{redact_sensitive_text(_bounded_stdout(run_output), serial)}"
                )
            if rc is None:
                raise GateError(
                    f"{KN_BUILD_GATE} could not capture the test exit rc for {module} "
                    f"(marker missing or non-numeric)\n"
                    f"remote stdout:\n{redact_sensitive_text(_bounded_stdout(run_output), serial)}"
                )
            rc_int = int(rc)
            # Read only this run's Konan_main logs by PID. No global hilog clear; the
            # -T Konan_main -P <pid> filter scopes the read to the current process.
            hilog = hdc_command(
                serial,
                "shell",
                f"hilog -x -T Konan_main -P {pid}",
                capture=True,
                check=False,
            ).stdout
            # Konan-first, GTest-fallback: parse the Konan summary from this
            # PID's Konan_main hilog first; only when it is None (no Konan
            # `finished:` marker) do we fall back to a GoogleTest final summary
            # parsed from remote shell stdout or PID-scoped hilog. A ValueError from either
            # parser propagates unchanged (a well-formed-looking but internally
            # inconsistent summary is not a silent None). Once a clean summary
            # exists, record executed/failed IMMEDIATELY, before the rc check,
            # so a later rc!=0 FAIL case always carries the parsed counts.
            summary = _parse_konan_summary(hilog)
            if summary is None:
                summary = _parse_gtest_summary(run_output, hilog)
            if summary is not None:
                executed, failed = summary
            if rc_int != 0:
                # rc!=0: root cause is the non-zero exit rc. The message also
                # carries the parsed test summary (if any), the failed test
                # name(s) (if any), and finally the bounded/redacted context.
                detail = (
                    f"failed with exit rc={rc_int} for {module} (pid={pid})"
                )
                if summary is not None:
                    detail += f"; parsed test summary: N={executed} M={failed}"
                    failed_names = _gtest_failed_test_names(run_output)
                    if failed_names:
                        detail += f"; failed test(s): {', '.join(failed_names)}"
                detail += "\n" + _test_output_context(hilog, run_output, serial)
                raise GateError(f"{KN_BUILD_GATE} " + detail)
            # rc==0 but no recognized summary: the process exited cleanly yet
            # produced neither a Konan `finished:` marker nor a GoogleTest final
            # total block. This is never a silent pass.
            if summary is None:
                raise GateError(
                    f"{KN_BUILD_GATE} did not produce a recognized "
                    f"Kotlin/Native or GoogleTest summary for {module} "
                    f"(pid={pid}): expected `finished: <N> tests, <M> failed` "
                    "or a GoogleTest final `[==========] N tests from S test "
                    "case(s) ran. (...)` total followed by `[ PASSED ] P "
                    "test(s).` and optional `[ SKIPPED ]`/`[ FAILED ]` counts "
                    "with P+K+F == N\n" + _test_output_context(hilog, run_output, serial)
                )
            # Validate summary invariants before recording a pass.
            if executed <= 0:
                raise GateError(
                    f"{KN_BUILD_GATE} summary for {module} (pid={pid}) has N<=0: "
                    f"N={executed} M={failed}; zero execution is not a pass\n"
                    + _test_output_context(hilog, run_output, serial)
                )
            if failed > executed:
                raise GateError(
                    f"{KN_BUILD_GATE} summary for {module} (pid={pid}) has M>N: "
                    f"N={executed} M={failed}\n"
                    + _test_output_context(hilog, run_output, serial)
                )
            if failed != 0:
                failed_names = _gtest_failed_test_names(run_output)
                detail = f"failed for {module} (pid={pid}): N={executed} M={failed}"
                if failed_names:
                    detail += f"; failed test(s): {', '.join(failed_names)}"
                detail += "\n" + _test_output_context(hilog, run_output, serial)
                raise GateError(f"{KN_BUILD_GATE} " + detail)
            duration_sec = time.time() - start_time
            log(
                f"{KN_BUILD_GATE} passed: {module} "
                f"(executedTestCount={executed} failedTestCount={failed})"
            )
            results.append(
                OhosTestCaseResult(
                    name=f"kn_run.{module}",
                    gate="kn",
                    mode=getattr(args, "mode", "run"),
                    modules=module,
                    renderer_backend=args.renderer_backend,
                    device=serial,
                    status="pass",
                    execution_state="executed",
                    duration_sec=duration_sec,
                    executed_test_count=executed,
                    failed_test_count=failed,
                )
            )
        except ReportedGateError:
            raise
        except Exception as exc:
            # Fallback safe parse: if this module produced a Konan summary in
            # its hilog, use it; otherwise try a GoogleTest summary from the
            # remote stdout or hilog. A parse ValueError here MUST NOT overwrite the
            # original exception; only a clean (N, M) is preserved on the FAIL
            # case. run_output is captured before this except, so it is safe to
            # reuse here.
            if summary is None:
                try:
                    parsed = _parse_konan_summary(hilog)
                except Exception:
                    parsed = None
                if parsed is None:
                    try:
                        parsed = _parse_gtest_summary(run_output, hilog)
                    except Exception:
                        parsed = None
                if parsed is not None:
                    summary = parsed
                    executed, failed = parsed
            duration_sec = time.time() - start_time
            safe_msg = _module_failure_message(module, str(exc), serial)
            fail_case = OhosTestCaseResult(
                name=f"kn_run.{module}",
                gate="kn",
                mode=getattr(args, "mode", "run"),
                modules=module,
                renderer_backend=args.renderer_backend,
                device=serial,
                status="fail",
                execution_state="incomplete",
                duration_sec=duration_sec,
                executed_test_count=executed if executed is not None else None,
                failed_test_count=failed if failed is not None else None,
                failure_message=safe_msg,
            )
            partial_cases = [*results, fail_case]
            raise ReportedGateError(safe_msg, partial_cases)
    return results


def _parse_pid(output: str) -> str | None:
    """Parse the KN_PID marker using strict whole-line matching.

    A line carrying the ``KN_PID=`` prefix must match the strict whole-line
    pattern (``^\\s*KN_PID=(\\d+)\\s*$``); malformed prefix lines raise
    ``ValueError``. Repeated identical values are accepted; conflicting values
    raise ``ValueError``. Returns ``None`` when no line carries the prefix.
    """
    values: List[str] = []
    for line in output.splitlines():
        if _KN_PID_MARKER not in line:
            continue
        m = _KN_PID_RE.match(line)
        if not m:
            raise ValueError(
                f"malformed KN_PID line (expected whole-line 'KN_PID=<digits>'): {line!r}"
            )
        values.append(m.group(1))
    if not values:
        return None
    distinct = set(values)
    if len(distinct) > 1:
        raise ValueError(
            "conflicting KN_PID values: " + ", ".join(sorted(distinct))
        )
    return values[-1]


def _parse_rc(output: str) -> str | None:
    """Parse the KN_RC marker using strict whole-line matching.

    A line carrying the ``KN_RC=`` prefix must match the strict whole-line
    pattern (``^\\s*KN_RC=([+-]?\\d+)\\s*$``); malformed prefix lines raise
    ``ValueError``. Repeated identical values are accepted; conflicting values
    raise ``ValueError``. Returns ``None`` when no line carries the prefix.
    """
    values: List[str] = []
    for line in output.splitlines():
        if _KN_RC_MARKER not in line:
            continue
        m = _KN_RC_RE.match(line)
        if not m:
            raise ValueError(
                f"malformed KN_RC line (expected whole-line 'KN_RC=[+-]?<digits>'): {line!r}"
            )
        values.append(m.group(1))
    if not values:
        return None
    distinct = set(values)
    if len(distinct) > 1:
        raise ValueError(
            "conflicting KN_RC values: " + ", ".join(sorted(distinct))
        )
    return values[-1]


def _parse_konan_summary(hilog: str) -> tuple[int, int] | None:
    """Parse the Konan test runner summary from PID-scoped Konan_main hilog.

    Real hilog lines carry a time/PID/tag metadata prefix; only the line TAIL
    payload must be strictly ``finished: <N> tests, <M> failed``. Any line
    carrying ``finished:`` whose tail payload is malformed raises
    ``ValueError``. Repeated identical ``(N, M)`` summaries are accepted;
    conflicting summaries raise ``ValueError``. Returns ``(executed, failed)``
    when one distinct summary is present. Returns ``None`` when no line carries
    the prefix.
    """
    combos: List[tuple[int, int]] = []
    for line in hilog.splitlines():
        if "finished:" not in line:
            continue
        m = _KONAN_SUMMARY_RE.search(line)
        if not m:
            raise ValueError(
                f"malformed Konan summary line "
                f"(expected line-tail 'finished: <N> tests, <M> failed'): {line!r}"
            )
        combos.append((int(m.group(1)), int(m.group(2))))
    if not combos:
        return None
    distinct = set(combos)
    if len(distinct) > 1:
        raise ValueError(
            "conflicting Konan summaries: "
            + ", ".join(f"{e} tests, {f} failed" for e, f in sorted(distinct))
        )
    return combos[-1]


def _parse_gtest_summary(stdout: str, hilog: str = "") -> tuple[int, int] | None:
    """Parse a GoogleTest final summary from stdout or PID-scoped Konan_main hilog.

    Only the final ``[==========] N tests from S test cases ran. (...)`` line
    is the authoritative total; the leading ``Running`` preamble is ignored
    (it lacks `` ran.``). A line that looks like the final total (carries
    ``[==========]`` + `` ran.`` + ``from``) but does not match the strict
    total regex raises ``ValueError``. After the total, ``[ PASSED ] P
    tests.`` is required; ``[ SKIPPED ] K tests, listed below:`` and
    ``[ FAILED ] F tests, listed below:`` are optional count lines
    defaulting to 0. Each category must be internally consistent (repeats
    OK; conflict -> ValueError) and ``P + K + F == N`` must hold, else
    ValueError. Returns ``(N, F)`` (total, failed). Returns ``None`` when
    no final total is present.
    """
    hilog_payload = re.sub(r"^.*?\bKonan_main:[ \t]*", "", hilog, flags=re.MULTILINE)
    lines = (stdout + "\n" + hilog_payload).splitlines()
    totals: List[int] = []
    for line in lines:
        m = _GTEST_TOTAL_RE.match(line)
        if m:
            totals.append(int(m.group(1)))
            continue
        # A candidate total line (carries ` ran.` + `from`) that fails the
        # strict total regex is a malformed final total -> ValueError. The
        # `Running` preamble never qualifies as a candidate, so it is ignored.
        if _GTEST_TOTAL_CANDIDATE_RE.match(line):
            raise ValueError(
                f"malformed GoogleTest total line (expected '[==========] "
                f"N tests from S test cases ran. (...)'): {line!r}"
            )
    if not totals:
        return None
    distinct_totals = set(totals)
    if len(distinct_totals) > 1:
        raise ValueError(
            "conflicting GoogleTest totals: "
            + ", ".join(str(n) for n in sorted(distinct_totals))
        )
    n_total = totals[-1]
    # The PASSED/SKIPPED/FAILED count lines belong to the final summary block
    # (the LAST total). Parse only the lines that appear after that total.
    last_total_idx = max(
        i for i, ln in enumerate(lines) if _GTEST_TOTAL_RE.match(ln)
    )
    after = lines[last_total_idx + 1:]
    passed_vals: List[int] = []
    skipped_vals: List[int] = []
    failed_vals: List[int] = []
    for line in after:
        m = _GTEST_PASSED_RE.match(line)
        if m:
            passed_vals.append(int(m.group(1)))
            continue
        m = _GTEST_SKIPPED_COUNT_RE.match(line)
        if m:
            skipped_vals.append(int(m.group(1)))
            continue
        m = _GTEST_FAILED_COUNT_RE.match(line)
        if m:
            failed_vals.append(int(m.group(1)))
            continue
    if not passed_vals:
        raise ValueError(
            "GoogleTest final total present but missing required "
            "'[ PASSED ] P tests.' count line"
        )
    distinct_passed = set(passed_vals)
    if len(distinct_passed) > 1:
        raise ValueError(
            "conflicting GoogleTest PASSED counts: "
            + ", ".join(str(p) for p in sorted(distinct_passed))
        )
    p = passed_vals[-1]
    k = 0
    if skipped_vals:
        distinct_skipped = set(skipped_vals)
        if len(distinct_skipped) > 1:
            raise ValueError(
                "conflicting GoogleTest SKIPPED counts: "
                + ", ".join(str(x) for x in sorted(distinct_skipped))
            )
        k = skipped_vals[-1]
    f = 0
    if failed_vals:
        distinct_failed = set(failed_vals)
        if len(distinct_failed) > 1:
            raise ValueError(
                "conflicting GoogleTest FAILED counts: "
                + ", ".join(str(x) for x in sorted(distinct_failed))
            )
        f = failed_vals[-1]
    if p + k + f != n_total:
        raise ValueError(
            f"GoogleTest summary mismatch: P+K+F={p}+{k}+{f}="
            f"{p + k + f} != N={n_total}"
        )
    return (n_total, f)


def _gtest_failure_context(stdout: str) -> str:
    """Return the bounded first failure fragment from GoogleTest stdout.

    Scans the run body: every ``[ RUN ]`` line updates the candidate start,
    and the FIRST subsequent ``[ FAILED ] <name> (N ms)`` result line closes
    the fragment. This way a preceding PASSING test's RUN line is never folded
    into a later failure's context. The fragment is bounded with head+tail
    truncation to ``_KN_STDOUT_CONTEXT_CHARS``. Returns the empty string when
    no ``[ RUN ]`` or no subsequent inline ``[ FAILED ] ... (N ms)`` exists.
    No redaction here; callers redact.
    """
    lines = stdout.splitlines()
    run_idx = None
    for i, line in enumerate(lines):
        if _GTEST_RUN_OPEN_RE.match(line):
            # Advance the candidate start to the latest RUN line so only the
            # immediately-following FAILED result closes the fragment.
            run_idx = i
            continue
        if run_idx is not None and _GTEST_FAILED_RESULT_RE.match(line):
            fragment = "\n".join(lines[run_idx:i + 1])
            return _bounded_head_tail(fragment, _KN_STDOUT_CONTEXT_CHARS)
    return ""


def _gtest_failed_test_names(stdout: str) -> List[str]:
    """Return de-duplicated failed test names from the final FAILED listing.

    Only names AFTER the final ``[ FAILED ] F tests, listed below:`` listing
    header are collected. The count/header line itself is excluded (it matches
    the count regex, not the name capture after the header), inline result
    lines ``[ FAILED ] <name> (N ms)`` are skipped (they carry a trailing
    ``(N ms)``), and iteration stops at the ``N FAILED TEST(S)`` summary line.
    Names are de-duplicated preserving first-seen order. Returns ``[]`` when
    no final listing header is present.
    """
    lines = stdout.splitlines()
    # Locate the FINAL failed listing header (a FAILED count line carrying
    # `listed below:`).
    header_idx = None
    for i, line in enumerate(lines):
        if _GTEST_FAILED_LIST_HEADER_RE.match(line):
            header_idx = i
    if header_idx is None:
        return []
    names: List[str] = []
    seen = set()
    for line in lines[header_idx + 1:]:
        # Stop at the per-run total `` 1 FAILED TEST`` / ``N FAILED TESTS``.
        if re.match(r"^\s*\d+\s+FAILED\s+TESTS?\s*$", line):
            break
        # Skip the count/header line shape and inline result lines.
        if _GTEST_FAILED_COUNT_RE.match(line):
            continue
        if _GTEST_FAILED_RESULT_RE.match(line):
            continue
        m = _GTEST_FAILED_NAME_RE.match(line)
        if m:
            name = m.group(1)
            if name not in seen:
                seen.add(name)
                names.append(name)
    return names


def _test_output_context(hilog: str, run_output: str, serial: str) -> str:
    """Build a bounded, redacted failure context combining hilog + stdout.

    The ``hilog context:`` and ``remote stdout context:`` sections are ALWAYS
    present (even when the input is empty, in which case the existing helper
    returns the ``(empty)`` placeholder, which is then redacted). The
    ``gtest failure context:`` section appears only when a non-empty failure
    fragment was extracted from the remote stdout. Redaction runs after
    bounding so serial/workspace paths are scrubbed.
    """
    sections: List[str] = []
    hilog_ctx = _hilog_context(hilog)
    sections.append("hilog context:\n" + redact_sensitive_text(hilog_ctx, serial))
    gtest_frag = _gtest_failure_context(run_output) if run_output else ""
    if gtest_frag:
        sections.append(
            "gtest failure context:\n"
            + redact_sensitive_text(gtest_frag, serial)
        )
    stdout_ctx = _bounded_stdout(run_output)
    sections.append(
        "remote stdout context:\n" + redact_sensitive_text(stdout_ctx, serial)
    )
    return "\n".join(sections)


def _hilog_context(hilog: str) -> str:
    """Return a bounded tail of the PID-filtered hilog for failure messages.

    hdc_command already redacts serial/workspace paths; this keeps the context
    short so reports name the concrete failure without dumping the whole log.
    """
    lines = hilog.splitlines()
    tail = lines[-_KN_HILOG_CONTEXT_LINES:] if lines else []
    text = "\n".join(tail)
    if len(text) > _KN_HILOG_CONTEXT_CHARS:
        text = text[-_KN_HILOG_CONTEXT_CHARS:]
    return text or "(empty)"


def _bounded_stdout(stdout: str) -> str:
    """Truncate remote run stdout before it enters a GateError.

    Keeps the HEAD (the first marker/root-cause lines) and the TAIL (the
    most recent device output), joining them with an explicit
    ``<truncated>`` marker so a long stdout can never erase the root cause.
    Redaction happens after this bound so serial/path leakage is scrubbed too.
    """
    return _bounded_head_tail(stdout, _KN_STDOUT_CONTEXT_CHARS)


def _bounded_head_tail(text: str, budget: int) -> str:
    """Truncate ``text`` to at most ``budget`` chars, keeping head + tail.

    Strictly satisfies ``len(result) <= max(budget, 0)`` for every input,
    including ``budget <= 0`` and empty text (both yield the empty string,
    never the ``(empty)`` placeholder, which would itself violate the bound).
    Head carries the root-cause prefix; tail carries the most recent context.
    The middle is replaced by an explicit ``... <truncated N chars> ...``
    marker so the elision is visible and the total length stays within budget.
    """
    if budget <= 0:
        return ""
    if not text:
        return ""
    if len(text) <= budget:
        return text
    marker = "... <truncated> ..."
    avail = budget - len(marker)
    if avail <= 0:
        # Budget too small to carry a marker; hard-truncate to budget.
        return text[:budget]
    head_n = avail // 2
    tail_n = avail - head_n
    dropped = len(text) - (head_n + tail_n)
    marker = f"... <truncated {dropped} chars> ..."
    # The count may have lengthened the marker; recompute the split so the
    # final head + marker + tail never exceeds the budget.
    avail = budget - len(marker)
    if avail <= 0:
        marker = "... <truncated> ..."
        avail = budget - len(marker)
    head_n = avail // 2
    tail_n = avail - head_n
    return text[:head_n] + marker + text[-tail_n:]


def _module_failure_message(module: str, detail: str, serial: str) -> str:
    """Build a bounded, redacted failure message that keeps the module prefix.

    Redaction runs FIRST (on prefix and detail separately) so the budget is
    allocated against the *actual* redacted lengths. A short redactable
    serial (len >= 4 but shorter than ``<DEVICE>``, e.g. ``"abcd"``) that
    redacts to the longer ``<DEVICE>`` can no longer push the final message
    past the budget after truncation. The ``KN module <module> failed: ``
    prefix is preserved verbatim; the remaining budget goes to the redacted
    detail via head+tail truncation (root-cause head + recent-context tail
    with an explicit ``<truncated>`` marker). No raw serial/home remains and
    the final length never exceeds ``_KN_STDOUT_CONTEXT_CHARS``.
    """
    redacted_prefix = redact_sensitive_text(f"KN module {module} failed: ", serial)
    redacted_detail = redact_sensitive_text(detail, serial)
    total_budget = _KN_STDOUT_CONTEXT_CHARS
    detail_budget = total_budget - len(redacted_prefix)
    if detail_budget <= 0:
        # Pathological module name overflow; hard-stop at the total budget.
        return redacted_prefix[:total_budget]
    bounded_detail = _bounded_head_tail(redacted_detail, detail_budget)
    msg = redacted_prefix + bounded_detail
    if len(msg) > total_budget:
        msg = msg[:total_budget]
    return msg


def probe_kn_native_execution(serial: str) -> None:
    probe_dir = f"{REMOTE_BASE}/exec_probe"
    # Fixed probe dir: only mkdir -p and overwrite (never rm/rmdir).
    hdc_command(serial, "shell", f"mkdir -p '{probe_dir}'")
    probe = hdc_command(
        serial,
        "shell",
        (
            f"cp /system/bin/toybox '{probe_dir}/toybox_exec_probe' && "
            f"chmod +x '{probe_dir}/toybox_exec_probe' && "
            f"'{probe_dir}/toybox_exec_probe' true"
        ),
        capture=True,
        check=False,
    )
    if probe.returncode != 0:
        raw_detail = probe.stdout.strip()
        safe_detail = redact_sensitive_text(_bounded_stdout(raw_detail), serial)
        if "Permission denied" in safe_detail:
            raise GateError(
                f"{KN_BUILD_GATE} native execution is blocked by this device policy: shell cannot execute "
                "files from writable test directories. Keep it as a link/build gate and run device-side "
                f"coverage through the {HAP_RUNTIME_GATE}."
            )
        raise GateError(f"{KN_BUILD_GATE} native execution probe failed: {safe_detail}")
