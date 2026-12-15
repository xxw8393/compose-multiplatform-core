#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""Consolidated self-test: validates parsers, tier semantics, visual markers, quarantine, golden assertions."""

from __future__ import annotations

import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile
from contextlib import contextmanager, redirect_stderr
from pathlib import Path
from xml.etree import ElementTree as ET

from ohos_hypium_device import OhosHypiumDevice
from ohos_test_common import (
    BUILD_TEST_HAP_SH,
    HAP_RUNTIME_GATE,
    RENDERING_VISUAL_TEST_CATALOG_KT,
    RENDERING_VISUAL_TEST_INDEX_PARAMETER,
    RENDERING_VISUAL_TEST_RUN_ID_PARAMETER,
    ROOT_DIR,
    SCRIPT_DIR,
    GateError,
    ReportedGateError,
    _read_text,
    hdc_command,
    log,
    redact_sensitive_text,
    resolve_device,
    run,
    run_streaming,
)
from ohos_test_modules import (
    apply_tier,
    assert_module_sources_consistent,
    assert_upstream_computation_cases_present,
    parse_catalog_module_ids,
    parse_computation_test_names,
    parse_gradle_module_ids,
    parse_hap_test_modules,
    parse_shell_module_ids,
    parse_visual_catalog_index,
    read_quarantine_ids,
    should_skip_visual_case,
)
from ohos_visual_gate import (
    check_render_backend_gate_log,
    check_visual_case_gate_log,
    visual_case_catalog_total,
    visual_case_done_passed,
    visual_case_done_total,
    visual_failure_hint,
)
from ohos_visual_goldens import (
    BACKEND_GOLDEN_SCOPE,
    SHARED_GOLDEN_SCOPE,
    resolve_visual_golden_policy,
)


def _resolve_trash_command() -> list[str] | None:
    """Find a recoverable-delete command; never return a permanent-delete API.

    macOS: fixed /usr/bin/trash (do NOT use shutil.which('trash') — a PATH
    shadow or shim must not change the recoverable-delete contract). Verified to
    exist at /usr/bin/trash on darwin. Linux: gio trash (GNOME) if available.
    Returns None when no reliable recycle-bin command exists — callers must then
    KEEP the path and log.
    """
    if sys.platform == "darwin":
        mac_trash = "/usr/bin/trash"
        if Path(mac_trash).is_file():
            return [mac_trash]
        # /usr/bin/trash is the canonical macOS Trash CLI; if missing, fall through
        # to None rather than trusting an unverified PATH binary.
        return None
    gio = shutil.which("gio")
    if gio:
        return [gio, "trash"]
    return None


def _trash_path(path: object) -> None:
    """Move a path to the system Trash/recycle bin; never permanently delete.

    No-op when the path does not exist. When no recoverable-delete command is
    available (e.g. a minimal Linux CI with no gio), the path is KEPT and a short
    notice is printed — never deleted. A found command that fails runs check=True
    so cleanup failures are surfaced, not swallowed.
    """
    p = Path(path)  # type: ignore[arg-type]
    if not p.exists() and not p.is_symlink():
        return
    target = str(p.resolve() if not p.is_symlink() else p)
    cmd = _resolve_trash_command()
    if cmd is None:
        print(
            f"[self-test] no recoverable-delete command found; keeping temp path: {target}",
            file=sys.stderr,
        )
        return
    subprocess.run(
        [*cmd, target],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )


@contextmanager
def _trashed_temp_dir(prefix: str):
    """Yield a fresh system-default temp dir; Trash the whole tree on exit (no rmtree).

    Uses tempfile.mkdtemp() with the system default temp dir (portable: /var/folders
    on macOS, /tmp on Linux). No weakref finalizer (unlike tempfile.TemporaryDirectory),
    so cleanup is strictly Trash-on-exit. Yields str so existing `with ... as x:`
    bodies that treat x as a str work unchanged.
    """
    path = Path(tempfile.mkdtemp(prefix=prefix))
    try:
        yield str(path)
    finally:
        _trash_path(path)


def run_self_test() -> None:
    from ohos_compose_tests import _run_reported_case
    from ohos_hap_artifacts import (
        archive_hap_provenance_for_report,
        capture_fresh_hap_artifacts,
        extract_leaf_certificate_sha256_from_verifier_output,
        load_build_report_reference,
        load_hap_artifact_manifest,
        record_build_report_reference,
        select_fresh_hap_output,
    )
    from ohos_hap_gate import (
        _archives_haps_in_current_report,
        _load_current_hap_artifacts,
        parse_hypium_case_results,
        select_visual_case_indexes,
    )
    from ohos_kn_tiers import (
        KN_TIER_CHOICES,
        _STATIC_KN_TIER_MODULES,
        _verify_tier_metadata,
        current_mpp_ohos_test_modules,
        kn_modules_for_tier,
        parse_mpp_ohos_test_modules,
        parse_kn_modules,
        validate_kn_ci_profile,
        verify_kn_tier_metadata,
    )
    from ohos_test_report import (
        OhosTestArtifact,
        OhosTestCaseResult,
        OhosTestReportRecorder,
        _failure_excerpt,
        write_ohos_test_report,
    )
    from ohos_vendor_info_self_test import run_vendor_info_self_test

    run_vendor_info_self_test()

    # Pure-memory assertion: the failure-report excerpt must keep BOTH the
    # root-cause exception and the failed test name, not just the final
    # FAILED listing lines.
    _excerpt_case = OhosTestCaseResult(
        name="self_test_gtest_excerpt",
        status="FAIL",
        duration_sec=0,
        gate="kn",
        mode="run",
        modules="compose/runtime/runtime",
        renderer_backend="fusion-renderer",
        device="",
        failure_message="\n".join(
            [
                "KN module compose/runtime/runtime failed:",
                "gtest failure context:",
                "[ RUN ] SampleSuite.timeout",
                "kotlinx.coroutines.test.UncompletedCoroutinesError: timed out",
                "[ FAILED ] SampleSuite.timeout (30000 ms)",
            ]
        ),
    )
    _excerpt = _failure_excerpt(_excerpt_case)
    if "UncompletedCoroutinesError" not in _excerpt or "SampleSuite.timeout" not in _excerpt:
        raise GateError(
            "self-test: failure excerpt lost GTest root cause or failed test name"
        )

    verify_kn_tier_metadata()

    # ---- P1: lazy mpp — non-full/HAP-only paths never touch mpp ----
    # A failing loader proves legacy/smoke/expanded + unknown tier do NOT read mpp.
    mpp_call_count = 0

    def _failing_mpp_loader():
        nonlocal mpp_call_count
        mpp_call_count += 1
        raise AssertionError("self-test: mpp was read during a non-full tier path")

    for static_tier in ("legacy", "smoke", "expanded"):
        modules = kn_modules_for_tier(static_tier, mpp_loader=_failing_mpp_loader)
        if not modules:
            raise GateError(f"self-test: KN tier {static_tier} resolved empty")
    # unknown tier must raise ValueError without touching mpp
    try:
        kn_modules_for_tier("nonexistent", mpp_loader=_failing_mpp_loader)
        raise GateError("self-test: unknown KN tier was accepted")
    except ValueError as error:
        if "nonexistent" not in str(error):
            raise
    if mpp_call_count != 0:
        raise GateError(
            "self-test: static/unknown KN tier paths read mpp (HAP/KN independence violated)"
        )
    # full tier must call the injected loader and absorb its modules (lazy).
    injected_modules = ("compose/fake/injected-a", "collection/collection")
    full_via_inject = kn_modules_for_tier("full", mpp_loader=lambda: injected_modules)
    if "compose/fake/injected-a" not in full_via_inject:
        raise GateError("self-test: KN full tier did not absorb injected mpp modules")
    if not set(_STATIC_KN_TIER_MODULES["expanded"]).issubset(full_via_inject):
        raise GateError("self-test: KN full tier lost expanded modules")
    # Negative: a synthetic full that omits an injected mpp module must fail drift
    # check (the raw mpp aggregate, not the merged full, is what drives coverage).
    full_missing_injected = tuple(_STATIC_KN_TIER_MODULES["expanded"])
    missing_inject_mapping = {
        "legacy": _STATIC_KN_TIER_MODULES["legacy"],
        "smoke": _STATIC_KN_TIER_MODULES["smoke"],
        "expanded": _STATIC_KN_TIER_MODULES["expanded"],
        "full": full_missing_injected,
    }
    try:
        _verify_tier_metadata(
            missing_inject_mapping, mpp_modules=injected_modules
        )
        raise GateError(
            "self-test: full missing an injected mpp module was accepted"
        )
    except ValueError as error:
        if (
            "missing modules from mpp testOhosArm64Paths" not in str(error)
            or "compose/fake/injected-a" not in str(error)
        ):
            raise

    try:
        run_streaming(
            [
                sys.executable,
                "-c",
                (
                    "print('SELF_TEST_STREAM_ROOT_CAUSE'); "
                    "[print('tail-' + str(i) + '-' + ('x' * 120)) for i in range(80)]; "
                    "raise SystemExit(7)"
                ),
            ]
        )
        raise GateError("self-test: failing streaming command was accepted")
    except subprocess.CalledProcessError as error:
        if error.returncode != 7 or "SELF_TEST_STREAM_ROOT_CAUSE" not in (error.stdout or ""):
            raise GateError(
                "self-test: streaming command did not retain failure output"
            ) from error

    class _ReportArgs:
        mode = "run"
        modules = "ui"
        renderer_backend = "skia"

    hypium_cases = parse_hypium_case_results(
        "\n".join(
            [
                "OHOS_REPORT_STATUS: test=snapshot.read_observer_sees_reads",
                "OHOS_REPORT_STATUS_CODE: 1",
                "OHOS_REPORT_STATUS: test=snapshot.read_observer_sees_reads",
                "OHOS_REPORT_STATUS_CODE: 0",
                "OHOS_REPORT_STATUS: test=state.mutableStateOf_update_value",
                "OHOS_REPORT_STATUS_CODE: 1",
                "OHOS_REPORT_STATUS: test=state.mutableStateOf_update_value",
                "OHOS_REPORT_STATUS_CODE: 0",
            ]
        ),
        "device-1",
        _ReportArgs(),
    )
    if [case.name for case in hypium_cases] != [
        "hypium.snapshot.read_observer_sees_reads",
        "hypium.state.mutableStateOf_update_value",
    ]:
        raise GateError("self-test: Hypium case parser did not produce per-case results")

    # ---- Hypium summary contract: _parse_hypium_summary / _validate_hypium_summary ----
    # Pure-function checks: valid summaries pass; every contract violation
    # raises ReportedGateError whose outer message AND partial_cases[-1] carry
    # the clear root-cause, partial_cases == parsed business cases + exactly
    # one hypium.summary FAIL (no duplicate names), and raw serial/home/report
    # path never reach partial_cases. Synthetic numbers are arbitrary.
    from ohos_hap_gate import (
        _HYPIUM_SUMMARY_BUDGET as _hsum_budget,
        _parse_hypium_summary as _phs,
        _validate_hypium_summary as _vhs,
    )
    from pathlib import Path as _Path
    _hsum_serial = "selftest-fake-hypium-serial-7H2"
    _hsum_home = str(Path.home())
    # Put the output file UNDER the home dir so the raw path genuinely contains
    # sensitive material the redaction must scrub (no vacuous redaction).
    _hsum_output_file = Path(_hsum_home) / "selftest-hypium-output.log"

    class _HSumArgs:
        mode = "run"
        modules = "ui"
        renderer_backend = "skia"

    def _business_cases(n_pass: int, n_fail: int = 0) -> list:
        from ohos_test_report import OhosTestCaseResult as _R
        cases = []
        for i in range(n_pass):
            cases.append(_R(
                name=f"hypium.pass.case{i}", status="PASS", duration_sec=0.0,
                gate="hap.hypium", mode="run", modules="ui",
                renderer_backend="skia", device=_hsum_serial,
            ))
        for i in range(n_fail):
            cases.append(_R(
                name=f"hypium.fail.case{i}", status="FAIL", duration_sec=0.0,
                gate="hap.hypium", mode="run", modules="ui",
                renderer_backend="skia", device=_hsum_serial,
                failure_message=f"Hypium status code 1",
            ))
        return cases

    def _run_validate(output_text: str, cases: list):
        # Work on a copy so the caller's list isn't mutated across checks.
        _vhs(output_text, list(cases), _hsum_serial, _HSumArgs())

    def _expect_summary_fail(output_text: str, cases: list, needle: str, what: str):
        try:
            _run_validate(output_text, cases)
            raise GateError(f"self-test: {what} was accepted (expected ReportedGateError)")
        except ReportedGateError as error:
            outer = error.args[0] if error.args else str(error)
            if needle not in outer:
                raise GateError(f"self-test: {what} outer error missing {needle!r}: {outer}")
            partial = error.partial_cases
            if not partial:
                raise GateError(f"self-test: {what} produced empty partial_cases")
            last = partial[-1]
            if last.name != "hypium.summary":
                raise GateError(f"self-test: {what} partial_cases[-1] is {last.name!r}, not hypium.summary")
            if last.normalized_status() != "FAIL":
                raise GateError(f"self-test: {what} summary case not FAIL")
            if needle not in (last.failure_message or ""):
                raise GateError(f"self-test: {what} summary case failure_message missing {needle!r}")
            names = [c.name for c in partial]
            if len(names) != len(set(names)):
                raise GateError(f"self-test: {what} duplicate case names: {names}")
            # Exactly one hypium.summary FAIL.
            if names.count("hypium.summary") != 1:
                raise GateError(f"self-test: {what} expected exactly one hypium.summary, got {names.count('hypium.summary')}")
            # Original business cases preserved, then exactly one summary FAIL appended.
            if partial[:-1] != cases:
                raise GateError(f"self-test: {what} did not preserve original business cases")
            if len(partial) != len(cases) + 1:
                raise GateError(f"self-test: {what} partial_cases len={len(partial)} != {len(cases)+1}")
            # No raw serial/home/report path in any partial_cases message or outer.
            if _hsum_serial in outer or _hsum_home in outer or str(_hsum_output_file) in outer:
                raise GateError(f"self-test: {what} outer error leaked serial/home/path")
            for c in partial:
                fm = c.failure_message or ""
                if _hsum_serial in fm or _hsum_home in fm or str(_hsum_output_file) in fm:
                    raise GateError(f"self-test: {what} case {c.name!r} leaked serial/home/path")

    def _expect_long_sensitive_fail(output_text: str, cases: list, needle: str, what: str):
        """Long+real-sensitive scenario: also assert the bounded redaction markers."""
        try:
            _run_validate(output_text, cases)
            raise GateError(f"self-test: {what} was accepted (expected ReportedGateError)")
        except ReportedGateError as error:
            outer = error.args[0] if error.args else str(error)
            partial = error.partial_cases
            last = partial[-1]
            fm = last.failure_message or ""
            # Root-cause needle must survive head truncation.
            if needle not in outer or needle not in fm:
                raise GateError(f"self-test: {what} root cause {needle!r} not in both outer+summary: {outer!r}")
            # Redaction markers present in both.
            if "<DEVICE>" not in outer or "<HOME>" not in outer:
                raise GateError(f"self-test: {what} outer missing <DEVICE>/<HOME>: {outer!r}")
            if "<DEVICE>" not in fm or "<HOME>" not in fm:
                raise GateError(f"self-test: {what} summary msg missing <DEVICE>/<HOME>: {fm!r}")
            # The output-file tail anchor survives the tail of the bounded message.
            if "selftest-hypium-output.log" not in outer:
                raise GateError(f"self-test: {what} lost the output-file tail anchor")
            # Truncation marker present (long noise must have been elided).
            if "<truncated" not in outer or "<truncated" not in fm:
                raise GateError(f"self-test: {what} missing <truncated> marker (outer={len(outer)} summary={len(fm)})")
            # Both strictly within the production budget.
            if len(outer) > _hsum_budget:
                raise GateError(f"self-test: {what} outer len={len(outer)} > budget={_hsum_budget}")
            if len(fm) > _hsum_budget:
                raise GateError(f"self-test: {what} summary msg len={len(fm)} > budget={_hsum_budget}")
            # No raw sensitive material anywhere.
            for text in (outer, *[c.failure_message or "" for c in partial]):
                if _hsum_serial in text or _hsum_home in text or str(_hsum_output_file) in text:
                    raise GateError(f"self-test: {what} leaked raw serial/home/path")
            # partial_cases exactness preserved.
            names = [c.name for c in partial]
            if len(names) != len(set(names)) or names.count("hypium.summary") != 1:
                raise GateError(f"self-test: {what} partial_cases exactness broken: {names}")
            if partial[:-1] != cases or len(partial) != len(cases) + 1:
                raise GateError(f"self-test: {what} did not preserve business cases + one summary FAIL")

    # --- parser: collects ALL explicit values (list per field); no last-wins ---
    _parsed = _phs("Tests run: 3, Failure: 0, Error: 0, Pass: 3, Ignore: 0, Skip: 0\n")
    if _parsed != {"tests_run": [3], "failure": [0], "error": [0], "pass": [3], "ignore": [0], "skip": [0]}:
        raise GateError(f"self-test: _parse_hypium_summary full parse mismatch: {_parsed}")
    # Repeated identical values are kept as repeats (caller decides agree/conflict).
    _parsed_repeat = _phs("Failure: 1\nFailure: 1\n")
    if _parsed_repeat["failure"] != [1, 1]:
        raise GateError(f"self-test: _parse_hypium_summary did not collect repeats: {_parsed_repeat}")
    _parsed_missing = _phs("Tests run: 3, Failure: 0, Error: 0, Pass: 3\n")
    if _parsed_missing["ignore"] != [] or _parsed_missing["skip"] != []:
        raise GateError("self-test: _parse_hypium_summary treated missing Ignore/Skip as non-empty")
    if _phs("Ignored: 2\nSkipped: 1\n") != {"tests_run": [], "failure": [], "error": [], "pass": [], "ignore": [2], "skip": [1]}:
        raise GateError("self-test: _parse_hypium_summary did not accept Ignored/Skipped synonyms")

    # --- valid: optional Ignore:0 Skip:0, ResultCode 0 ---
    _run_validate(
        "OHOS_REPORT_STATUS: test=a\nOHOS_REPORT_STATUS_CODE: 0\n"
        "OHOS_REPORT_STATUS: test=b\nOHOS_REPORT_STATUS_CODE: 0\n"
        "Tests run: 2, Failure: 0, Error: 0, Pass: 2, Ignore: 0, Skip: 0\n"
        "TestFinished-ResultCode: 0\n",
        _business_cases(2),
    )
    # valid: optional Ignore/Skip missing -> treated as 0 (arithmetic still holds).
    _run_validate(
        "OHOS_REPORT_STATUS: test=a\nOHOS_REPORT_STATUS_CODE: 0\n"
        "OHOS_REPORT_STATUS: test=b\nOHOS_REPORT_STATUS_CODE: 0\n"
        "Tests run: 2, Failure: 0, Error: 0, Pass: 2\n"
        "TestFinished-ResultCode: 0\n",
        _business_cases(2),
    )

    # --- negative: each contract violation, in isolation ---
    _ok_summary = "Tests run: 1, Failure: 0, Error: 0, Pass: 1\nTestFinished-ResultCode: 0\n"
    # missing required field (no Pass)
    _expect_summary_fail("Tests run: 1, Failure: 0, Error: 0\nTestFinished-ResultCode: 0\n", _business_cases(1), "Pass missing", "missing Pass field")
    # Tests run=0
    _expect_summary_fail("Tests run: 0, Failure: 0, Error: 0, Pass: 0\nTestFinished-ResultCode: 0\n", _business_cases(0), "Tests run=0", "Tests run=0")
    # parsed count mismatch (Tests run=2 but one business case)
    _expect_summary_fail("Tests run: 2, Failure: 0, Error: 0, Pass: 1\nTestFinished-ResultCode: 0\n", _business_cases(1), "parsed case count", "count mismatch")
    # Pass mismatch (parsed 2 PASS but summary Pass=1)
    _expect_summary_fail("Tests run: 2, Failure: 0, Error: 0, Pass: 1\nTestFinished-ResultCode: 0\n", _business_cases(2), "parsed PASS", "Pass mismatch")
    # Failure+Error mismatch (one FAIL business case but Failure=0)
    _expect_summary_fail("Tests run: 1, Failure: 0, Error: 0, Pass: 1\nTestFinished-ResultCode: 0\n", _business_cases(0, 1), "Failure+Error", "Failure+Error mismatch")
    # total arithmetic mismatch: Tests run=2 != Pass(2)+Failure(0)+Error(0)+Ignore(1)+Skip(0)=3
    _expect_summary_fail("Tests run: 2, Failure: 0, Error: 0, Pass: 2, Ignore: 1\nTestFinished-ResultCode: 0\n", _business_cases(2), "total mismatch", "total arithmetic mismatch")
    # Ignore>0
    _expect_summary_fail("Tests run: 1, Failure: 0, Error: 0, Pass: 1, Ignore: 1\nTestFinished-ResultCode: 0\n", _business_cases(1), "Ignore=1", "Ignore>0")
    # Skip>0
    _expect_summary_fail("Tests run: 1, Failure: 0, Error: 0, Pass: 1, Skip: 1\nTestFinished-ResultCode: 0\n", _business_cases(1), "Skip=1", "Skip>0")
    # ResultCode missing
    _expect_summary_fail("Tests run: 1, Failure: 0, Error: 0, Pass: 1\n", _business_cases(1), "ResultCode missing", "ResultCode missing")
    # ResultCode non-zero
    _expect_summary_fail("Tests run: 1, Failure: 0, Error: 0, Pass: 1\nTestFinished-ResultCode: 1\n", _business_cases(1), "non-zero", "ResultCode non-zero")
    # ResultCode conflict (0 and 1)
    _expect_summary_fail("Tests run: 1, Failure: 0, Error: 0, Pass: 1\nTestFinished-ResultCode: 0\nTestFinished-ResultCode: 1\n", _business_cases(1), "conflicting", "ResultCode conflict")
    # ResultCode malformed (prefix present but not whole-line int)
    _expect_summary_fail("Tests run: 1, Failure: 0, Error: 0, Pass: 1\nTestFinished-ResultCode: OK\n", _business_cases(1), "malformed", "ResultCode malformed")

    # --- conflict: a field with two DISTINCT explicit values must NOT be masked ---
    # by last-wins. _validate must surface it as a hypium.summary FAIL preserving
    # the already-parsed business cases (no bare ValueError that drops them).
    _expect_summary_fail(
        "Tests run: 1, Failure: 1, Error: 0, Pass: 0\nFailure: 0\nTestFinished-ResultCode: 0\n",
        _business_cases(0, 1), "conflicting values", "Failure conflict",
    )
    # Ignore synonym conflict (Ignore:1 then Ignored:2) bucketed together.
    _expect_summary_fail(
        "Tests run: 1, Failure: 0, Error: 0, Pass: 1, Ignore: 1\nIgnored: 2\nTestFinished-ResultCode: 0\n",
        _business_cases(1), "conflicting values", "Ignore conflict",
    )
    # Skip synonym conflict (Skip:1 then Skipped:2) bucketed together.
    _expect_summary_fail(
        "Tests run: 1, Failure: 0, Error: 0, Pass: 1, Skip: 1\nSkipped: 2\nTestFinished-ResultCode: 0\n",
        _business_cases(1), "conflicting values", "Skip conflict",
    )
    # Same-LINE same-field conflict: `Failure:1 ... Failure:0` on one line must
    # collect BOTH values (finditer, not first-match) and surface as a conflict.
    _expect_summary_fail(
        "Tests run: 1, Failure: 1, Error: 0, Pass: 0, Failure: 0\nTestFinished-ResultCode: 0\n",
        _business_cases(0, 1), "conflicting values", "same-line Failure conflict",
    )
    # Same-line REPEATED identical values are accepted (parser collects both;
    # validator treats repeats as agreement).
    _same_line_repeat = _phs("Tests run: 1, Failure: 0, Error: 0, Pass: 1, Pass: 1\n")
    if _same_line_repeat["pass"] != [1, 1]:
        raise GateError(
            f"self-test: _parse_hypium_summary did not collect same-line repeats: {_same_line_repeat}"
        )
    _run_validate(
        "OHOS_REPORT_STATUS: test=a\nOHOS_REPORT_STATUS_CODE: 0\n"
        "Tests run: 1, Failure: 0, Error: 0, Pass: 1, Pass: 1\nTestFinished-ResultCode: 0\n",
        _business_cases(1),
    )

    # --- long+real-sensitive scenario: non-vacuous redaction + bounded head+tail ---
    # One failing input carries OHOS_REPORT_STATUS: stream= content with the raw
    # serial, the home path, the output-file path, and 6000 chars of noise. The
    # contract still fails on a real defect (Tests run mismatch), and the
    # bounded message must keep the root-cause head + the output-file tail,
    # carry <DEVICE>/<HOME>/<truncated>, stay <= budget, and leak nothing raw.
    _long_noise = "Z" * 6000
    _long_sensitive_output = (
        f"OHOS_REPORT_STATUS: stream=BEGIN device={_hsum_serial} "
        f"home={_hsum_home} log={_hsum_output_file} {_long_noise}\n"
        "Tests run: 5, Failure: 0, Error: 0, Pass: 1\n"
        "TestFinished-ResultCode: 0\n"
    )
    _expect_long_sensitive_fail(
        _long_sensitive_output, _business_cases(1),
        "parsed case count", "long-sensitive stream",
    )

    with _trashed_temp_dir("compose-ohos-report.") as report_dir:
        write_ohos_test_report(
            Path(report_dir),
            [
                OhosTestCaseResult(
                    name="self_test_pass",
                    status="PASS",
                    duration_sec=1.25,
                    gate="self-test",
                    mode="build",
                    modules="all",
                    renderer_backend="fusion-renderer",
                    device="",
                ),
                OhosTestCaseResult(
                    name="hap_run_failure",
                    status="FAIL",
                    duration_sec=2.5,
                    gate="hap",
                    mode="run",
                    modules="ui",
                    renderer_backend="skia",
                    device="device-1",
                    failure_message=(
                        f"Hypium Failure: 1 workspace={ROOT_DIR} device=device-1"
                    ),
                ),
                OhosTestCaseResult(
                    name="visual.compose.color.blocks",
                    status="PASS",
                    duration_sec=3.75,
                    gate="hap.visual",
                    mode="run",
                    modules="ui",
                    renderer_backend="fusion-renderer",
                    device="device-1",
                ),
                OhosTestCaseResult(
                    name="visual.skipped",
                    status="SKIP",
                    duration_sec=0.0,
                    gate="hap.visual",
                    mode="run",
                    modules="ui",
                    renderer_backend="fusion-renderer",
                    device="device-1",
                    failure_message="suite mismatch: required=Compose actual=ArkUIView",
                ),
            ],
            artifacts=[
                OhosTestArtifact(
                    name="hap.main",
                    path="artifacts/hap/main-deadbeef.hap",
                    sha256="a" * 64,
                    size_bytes=123,
                )
            ],
            provenance={
                "rendererBackend": "fusion-renderer",
                "bundleName": "org.jetbrains.compose.testapp",
                "deviceSerial": "selftest-secret-serial",
                "signingConfigPath": "/selftest/secret/signing/profile.p7b",
                "keyPassword": "selftest-secret-key-pw",
                "signing": {
                    "status": "unsigned",
                    "signerIdentityType": "leaf-certificate-sha256",
                    "signerIdentitySha256": "c" * 64,
                    "signingConfigPath": "/selftest/secret/signing/inner.p7b",
                    "keyPassword": "selftest-inner-key-pw",
                },
                "nativeLibraries": [
                    {
                        "path": "libs/arm64-v8a/libkn.so",
                        "sha256": "b" * 64,
                    }
                ],
            },
        )
        summary_json = Path(report_dir) / "summary.json"
        summary_text = Path(report_dir) / "summary.txt"
        failures_text = Path(report_dir) / "failures.txt"
        junit_xml = Path(report_dir) / "TEST-compose-ohos.xml"
        if not summary_json.is_file():
            raise GateError("self-test: report summary.json was not generated")
        if '"failed": 1' not in summary_json.read_text(encoding="utf-8"):
            raise GateError("self-test: report summary.json did not include failed count")
        if "visual.compose.color.blocks" not in summary_json.read_text(encoding="utf-8"):
            raise GateError("self-test: report summary.json did not include visual case")
        summary_json_text = summary_json.read_text(encoding="utf-8")
        if (
            '"bundleName": "org.jetbrains.compose.testapp"' not in summary_json_text
            or ('"sha256": "' + ("a" * 64) + '"') not in summary_json_text
            or ('"sha256": "' + ("b" * 64) + '"') not in summary_json_text
            or ('"signerIdentitySha256": "' + ("c" * 64) + '"') not in summary_json_text
            or '"rendererBackend": "fusion-renderer"' not in summary_json_text
        ):
            raise GateError("self-test: report lost HAP/backend provenance")
        if '"deviceSerial": "<DEVICE>"' not in summary_json_text:
            raise GateError(
                "self-test: report did not redact deviceSerial by field name"
            )
        if (
            '"signingConfigPath": "<REDACTED>"' not in summary_json_text
            or '"keyPassword": "<REDACTED>"' not in summary_json_text
        ):
            raise GateError(
                "self-test: report did not redact signing/credential fields by name"
            )
        if not summary_text.is_file() or not failures_text.is_file():
            raise GateError("self-test: human-readable failure reports were not generated")
        summary_content = summary_text.read_text(encoding="utf-8")
        failures_content = failures_text.read_text(encoding="utf-8")
        if "Failure location:" not in summary_content or "hap_run_failure" not in summary_content:
            raise GateError("self-test: report summary did not surface the failed case")
        if "Hypium Failure: 1" not in failures_content:
            raise GateError("self-test: failure report did not include the root cause")
        tree = ET.parse(str(junit_xml))
        failure_nodes = tree.findall(".//failure")
        if len(failure_nodes) != 1:
            raise GateError("self-test: report JUnit XML failure node count mismatch")
        if "Hypium Failure: 1" not in (failure_nodes[0].text or ""):
            raise GateError("self-test: report JUnit XML failure message missing")
        report_text = "\n".join(
            path.read_text(encoding="utf-8")
            for path in [
                summary_json,
                summary_text,
                failures_text,
                junit_xml,
                *sorted((Path(report_dir) / "logs").glob("*.log")),
            ]
        )
        if (
            str(ROOT_DIR) in report_text
            or str(Path.home()) in report_text
            or "device-1" in report_text
            or "selftest-secret-serial" in report_text
            or "selftest-secret-key-pw" in report_text
            or "selftest-inner-key-pw" in report_text
            or "/selftest/secret/signing/profile.p7b" in report_text
            or "/selftest/secret/signing/inner.p7b" in report_text
        ):
            raise GateError(
                "self-test: report leaked device, signing, or credential material"
            )
        if (
            "<WORKSPACE>" not in report_text
            or "<DEVICE>" not in report_text
            or "<REDACTED>" not in report_text
        ):
            raise GateError("self-test: report redaction markers missing")

        seam_recorder = OhosTestReportRecorder(Path(report_dir) / "seam")
        partial_cases = [
            OhosTestCaseResult(
                name="visual.partial_pass",
                status="PASS",
                duration_sec=0.1,
                gate="hap.visual",
                mode="run",
                modules="ui",
                renderer_backend="skia",
                device="device-1",
            ),
            OhosTestCaseResult(
                name="visual.partial_fail",
                status="FAIL",
                duration_sec=0.2,
                gate="hap.visual",
                mode="run",
                modules="ui",
                renderer_backend="skia",
                device="device-1",
                failure_message="golden mismatch",
            ),
        ]

        def fail_with_partial_cases():
            raise ReportedGateError("visual gate failed", partial_cases)

        try:
            _run_reported_case(
                seam_recorder,
                "hap_run",
                "hap",
                _ReportArgs(),
                "device-1",
                fail_with_partial_cases,
            )
            raise GateError("self-test: partial gate failure was accepted")
        except ReportedGateError:
            pass
        try:
            _run_reported_case(
                seam_recorder,
                "ordinary_exception",
                "hap",
                _ReportArgs(),
                "device-1",
                lambda: (_ for _ in ()).throw(OSError("missing executable")),
            )
            raise GateError("self-test: ordinary exception was accepted")
        except OSError:
            pass
        seam_recorder.write()
        seam_summary = (Path(report_dir) / "seam" / "summary.json").read_text(
            encoding="utf-8"
        )
        for expected in [
            '"name": "visual.partial_pass"',
            '"name": "visual.partial_fail"',
            '"name": "hap_run"',
            '"name": "ordinary_exception"',
        ]:
            if expected not in seam_summary:
                raise GateError(
                    f"self-test: failure seam report missing case {expected}"
                )

        empty_dir = Path(report_dir) / "empty"
        write_ohos_test_report(empty_dir, [])
        if '"result": "FAIL"' not in (empty_dir / "summary.json").read_text(
            encoding="utf-8"
        ):
            raise GateError("self-test: empty report was accepted as PASS")

    # ---- executionState + optional executed/failed counts across all outputs ----
    # Verifies: legal executionState values serialize everywhere; illegal values
    # fail loud; executedTestCount/failedTestCount appear in JSON, case log,
    # summary.txt, failures.txt and JUnit when present; and are omitted (never
    # fabricated as 0) when None. KN contract: kn_build PASS ->
    # linked-not-executed; kn_run PASS -> executed; KN FAIL/SKIP -> incomplete;
    # non-KN -> not-applicable (default).
    with _trashed_temp_dir("compose-ohos-execstate.") as execstate_dir:
        execstate_path = Path(execstate_dir)
        illegal_case = OhosTestCaseResult(
            name="kn_run.illegal",
            status="PASS",
            duration_sec=0.0,
            gate="kn",
            mode="run",
            modules="collection/collection",
            renderer_backend="skia",
            device="",
            execution_state="bogus-state",
        )
        try:
            illegal_case.normalized_execution_state()
            raise GateError("self-test: illegal executionState was accepted")
        except ValueError as error:
            if "executionState" not in str(error):
                raise

        write_ohos_test_report(
            execstate_path,
            [
                OhosTestCaseResult(
                    name="kn_run.collection_collection",
                    status="PASS",
                    duration_sec=1.0,
                    gate="kn",
                    mode="run",
                    modules="collection/collection",
                    renderer_backend="skia",
                    device="",
                    execution_state="executed",
                    executed_test_count=7,
                    failed_test_count=0,
                ),
                OhosTestCaseResult(
                    name="kn_build",
                    status="PASS",
                    duration_sec=2.0,
                    gate="kn",
                    mode="build",
                    modules="collection/collection",
                    renderer_backend="skia",
                    device="",
                    execution_state="linked-not-executed",
                ),
                OhosTestCaseResult(
                    name="kn_run.fail_module",
                    status="FAIL",
                    duration_sec=3.0,
                    gate="kn",
                    mode="run",
                    modules="compose/runtime/runtime",
                    renderer_backend="skia",
                    device="",
                    failure_message="KN runner failed: executed=2 failed=1",
                    execution_state="incomplete",
                    executed_test_count=2,
                    failed_test_count=1,
                ),
                OhosTestCaseResult(
                    name="hap_run",
                    status="PASS",
                    duration_sec=4.0,
                    gate="hap",
                    mode="run",
                    modules="ui",
                    renderer_backend="fusion-renderer",
                    device="",
                ),
            ],
        )
        es_json = (execstate_path / "summary.json").read_text(encoding="utf-8")
        es_summary = (execstate_path / "summary.txt").read_text(encoding="utf-8")
        es_failures = (execstate_path / "failures.txt").read_text(encoding="utf-8")
        es_junit = (execstate_path / "TEST-compose-ohos.xml").read_text(encoding="utf-8")
        # JSON: parse and inspect case objects directly (string-splitting is fragile
        # because case names also appear in logFile values).
        es_data = json.loads(es_json)
        es_cases = {c["name"]: c for c in es_data["cases"]}
        if es_cases["kn_run.collection_collection"].get("executedTestCount") != 7:
            raise GateError("self-test: report JSON dropped KN executedTestCount")
        if es_cases["kn_run.collection_collection"].get("failedTestCount") != 0:
            raise GateError("self-test: report JSON dropped KN failedTestCount")
        if es_cases["kn_run.fail_module"].get("executedTestCount") != 2:
            raise GateError("self-test: report JSON dropped failed-case executedTestCount")
        if es_cases["kn_run.fail_module"].get("failedTestCount") != 1:
            raise GateError("self-test: report JSON dropped failed-case failedTestCount")
        # kn_build has no counts -> field must be absent (not fabricated as 0).
        if "executedTestCount" in es_cases["kn_build"] or "failedTestCount" in es_cases["kn_build"]:
            raise GateError("self-test: report JSON fabricated counts for a None case")
        # hap_run (non-KN) defaults to not-applicable and must carry no counts.
        if "executedTestCount" in es_cases["hap_run"] or "failedTestCount" in es_cases["hap_run"]:
            raise GateError("self-test: report JSON fabricated counts for non-KN case")
        # executionState serialized for every legal value, per the KN contract.
        for name, state in [
            ("kn_run.collection_collection", "executed"),
            ("kn_build", "linked-not-executed"),
            ("kn_run.fail_module", "incomplete"),
            ("hap_run", "not-applicable"),
        ]:
            if es_cases[name].get("executionState") != state:
                raise GateError(
                    f"self-test: report JSON executionState mismatch for {name}: "
                    f"{es_cases[name].get('executionState')!r} != {state!r}"
                )

        # Case log: executionState + counts lines present/omitted correctly.
        kn_run_logs = sorted((execstate_path / "logs").glob("*kn_run.collection_collection*.log"))
        if not kn_run_logs:
            raise GateError("self-test: case log for kn_run.collection_collection not found")
        kn_run_log_text = kn_run_logs[0].read_text(encoding="utf-8")
        if "executionState=executed" not in kn_run_log_text:
            raise GateError("self-test: case log missing executionState=executed")
        if "executedTestCount=7" not in kn_run_log_text or "failedTestCount=0" not in kn_run_log_text:
            raise GateError("self-test: case log missing KN counts")
        kn_build_logs = sorted((execstate_path / "logs").glob("*kn_build*.log"))
        if not kn_build_logs:
            raise GateError("self-test: case log for kn_build not found")
        kn_build_log_text = kn_build_logs[0].read_text(encoding="utf-8")
        if "executionState=linked-not-executed" not in kn_build_log_text:
            raise GateError("self-test: case log missing executionState=linked-not-executed")
        if "executedTestCount=" in kn_build_log_text or "failedTestCount=" in kn_build_log_text:
            raise GateError("self-test: case log fabricated counts for a None case")

        # summary.txt: executionState + counts on case lines and failure block.
        if "executionState=executed" not in es_summary:
            raise GateError("self-test: summary.txt missing executionState on case line")
        if "executedTestCount=2" not in es_summary or "failedTestCount=1" not in es_summary:
            raise GateError("self-test: summary.txt missing failed-case counts")
        # failures.txt: executionState + counts in the failure block.
        if "executionState=incomplete" not in es_failures:
            raise GateError("self-test: failures.txt missing executionState")
        if "executedTestCount=2" not in es_failures or "failedTestCount=1" not in es_failures:
            raise GateError("self-test: failures.txt missing failed-case counts")
        # JUnit: executionState + count properties present/omitted correctly.
        es_tree = ET.fromstring(es_junit)
        kn_run_tc = next(tc for tc in es_tree.iter("testcase") if tc.get("name") == "kn_run.collection_collection")
        es_props = {p.get("name"): p.get("value") for p in kn_run_tc.find("properties")}
        if es_props.get("executionState") != "executed":
            raise GateError("self-test: JUnit missing executionState property")
        if es_props.get("executedTestCount") != "7" or es_props.get("failedTestCount") != "0":
            raise GateError("self-test: JUnit missing KN count properties")
        kn_build_tc = next(tc for tc in es_tree.iter("testcase") if tc.get("name") == "kn_build")
        kb_props = {p.get("name"): p.get("value") for p in kn_build_tc.find("properties")}
        if kb_props.get("executionState") != "linked-not-executed":
            raise GateError("self-test: JUnit missing kn_build executionState")
        if "executedTestCount" in kb_props or "failedTestCount" in kb_props:
            raise GateError("self-test: JUnit fabricated count properties for a None case")

    # ---- _execution_state_for: non-KN must be not-applicable (not "") ----
    # normalized_execution_state no longer swallows "" via `or`, so the helper
    # must never feed an empty string for non-KN cases.
    from ohos_compose_tests import _execution_state_for
    if _execution_state_for("hap", "hap_run", "PASS") != "not-applicable":
        raise GateError("self-test: _execution_state_for non-KN did not return not-applicable")
    if _execution_state_for("self-test", "self_test", "PASS") != "not-applicable":
        raise GateError("self-test: _execution_state_for self-test gate did not return not-applicable")
    if _execution_state_for("kn", "kn_build", "PASS") != "linked-not-executed":
        raise GateError("self-test: _execution_state_for kn_build PASS != linked-not-executed")
    if _execution_state_for("kn", "kn_run", "PASS") != "executed":
        raise GateError("self-test: _execution_state_for kn_run PASS != executed")
    if _execution_state_for("kn", "kn_run", "FAIL") != "incomplete":
        raise GateError("self-test: _execution_state_for KN FAIL != incomplete")
    if _execution_state_for("kn", "kn_run", "SKIP") != "incomplete":
        raise GateError("self-test: _execution_state_for KN SKIP != incomplete")

    # ---- write_ohos_test_report fails loud BEFORE writing any partial report ----
    # An illegal executionState OR status must raise before the directory is
    # created, so no consumer ever sees a half-written report.
    with _trashed_temp_dir("compose-ohos-loudgate.") as loudgate_dir:
        loudgate_path = Path(loudgate_dir)
        for idx, illegal_state in enumerate(["", None, "running", "passed"]):
            illegal_dir = loudgate_path / f"illegal_{idx}"
            try:
                write_ohos_test_report(
                    illegal_dir,
                    [
                        OhosTestCaseResult(
                            name="bad.state",
                            status="PASS",
                            duration_sec=0.0,
                            gate="kn",
                            mode="run",
                            modules="m",
                            renderer_backend="skia",
                            device="",
                            execution_state=illegal_state,
                        ),
                    ],
                )
                raise GateError(
                    f"self-test: write_ohos_test_report accepted illegal executionState={illegal_state!r}"
                )
            except ValueError as error:
                if "executionState" not in str(error):
                    raise
            if illegal_dir.exists():
                raise GateError(
                    "self-test: write_ohos_test_report created a directory before validation"
                )
        # Illegal status must also fail loud before writing.
        illegal_status_dir = loudgate_path / "illegal_status"
        try:
            write_ohos_test_report(
                illegal_status_dir,
                [
                    OhosTestCaseResult(
                        name="bad.status",
                        status="BROKEN",
                        duration_sec=0.0,
                        gate="kn",
                        mode="run",
                        modules="m",
                        renderer_backend="skia",
                        device="",
                    ),
                ],
            )
            raise GateError("self-test: write_ohos_test_report accepted illegal status")
        except ValueError as error:
            if "status" not in str(error).lower():
                raise
        if illegal_status_dir.exists():
            raise GateError(
                "self-test: write_ohos_test_report created a directory before status validation"
            )

        # Illegal executed/failed count pairs must raise before any file is
        # written. A FAIL case may still carry a LEGAL N/M pair (covered below).
        legal_counts_dir = loudgate_path / "legal_counts"
        write_ohos_test_report(
            legal_counts_dir,
            [
                OhosTestCaseResult(
                    name="kn_run.legal_counts",
                    status="FAIL",
                    duration_sec=0.0,
                    gate="kn",
                    mode="run",
                    modules="m",
                    renderer_backend="skia",
                    device="",
                    failure_message="boom",
                    execution_state="incomplete",
                    executed_test_count=3,
                    failed_test_count=1,
                ),
            ],
        )
        if not (legal_counts_dir / "summary.json").is_file():
            raise GateError("self-test: legal counts FAIL case did not produce a report")

        def _expect_bad_counts(label: str, **counts) -> None:
            bad_dir = loudgate_path / f"bad_counts_{label}"
            try:
                write_ohos_test_report(
                    bad_dir,
                    [
                        OhosTestCaseResult(
                            name=f"bad.counts.{label}",
                            status="PASS",
                            duration_sec=0.0,
                            gate="kn",
                            mode="run",
                            modules="m",
                            renderer_backend="skia",
                            device="",
                            **counts,
                        ),
                    ],
                )
                raise GateError(f"self-test: write_ohos_test_report accepted bad counts {label}")
            except ValueError:
                pass
            if bad_dir.exists():
                raise GateError(
                    f"self-test: write_ohos_test_report created a directory before counts validation ({label})"
                )

        _expect_bad_counts("executed_only", executed_test_count=3)
        _expect_bad_counts("failed_only", failed_test_count=1)
        _expect_bad_counts("negative_executed", executed_test_count=-1, failed_test_count=0)
        _expect_bad_counts("negative_failed", executed_test_count=2, failed_test_count=-1)
        _expect_bad_counts("bool_executed", executed_test_count=True, failed_test_count=False)
        _expect_bad_counts("failed_gt_executed", executed_test_count=2, failed_test_count=5)

    if parse_hap_test_modules("ui,runtime") != {"ui", "runtime"}:
        raise GateError("self-test: valid HAP module list was rejected")
    try:
        parse_hap_test_modules("runtim")
        raise GateError("self-test: invalid HAP module typo was accepted")
    except GateError as error:
        if "Invalid --modules value" not in str(error):
            raise
    try:
        parse_hap_test_modules("all,ui")
        raise GateError("self-test: mixed all HAP module list was accepted")
    except GateError as error:
        if "all cannot be combined" not in str(error):
            raise

    # ---- Four-source module id consistency ----
    assert_module_sources_consistent()
    build_test_hap = _read_text(BUILD_TEST_HAP_SH)
    if 'COMPOSE_OHOS_CORE_RENDERER_BACKEND:-both' not in build_test_hap:
        raise GateError("self-test: HAP build must default core renderer mode to both")
    if '-Pcompose.ohos.rendererbackend="$CORE_RENDERER_BACKEND"' not in build_test_hap:
        raise GateError("self-test: HAP build must pass core renderer mode separately")
    if '-Pcompose.ohos.test.rendererbackend="$RENDERER_BACKEND"' not in build_test_hap:
        raise GateError("self-test: HAP build must pass runtime renderer backend separately")
    if 'RENDERER_ARGS=(-Pcompose.ohos.rendererbackend="$RENDERER_BACKEND"' in build_test_hap:
        raise GateError("self-test: HAP build must not bind core renderer mode to runtime backend")
    # Sanity: the parsers themselves behave on synthetic inputs.
    if parse_shell_module_ids("        ui|geometry|unit|graphics|animation-core|runtime|material) ;;") != {
        "ui", "geometry", "unit", "graphics", "animation-core", "runtime", "material",
    }:
        raise GateError("self-test: shell module id parser failed")
    if parse_gradle_module_ids(
        'if (includeAll || testModules.contains("ui")) { }\n'
        'if (includeAll || testModules.contains("geometry")) { }\n'
        'x = testModules.contains("all")'
    ) != {"ui", "geometry"}:
        raise GateError("self-test: gradle module id parser failed")
    if parse_catalog_module_ids('OhosTestModuleDescriptor(\n id = "ui",\n id = "geometry",\n)') != {
        "ui", "geometry",
    }:
        raise GateError("self-test: catalog module id parser failed")

    # ---- Upstream-derived computation case onboarding anchors ----
    assert_upstream_computation_cases_present()

    # ---- Visual catalog index mirror ----
    # Do NOT hardcode specific migrated case ids/suites (they drift). Only assert the
    # catalog is non-empty and every entry has a non-blank id/suite with unique ids;
    # the production parser already enforces the latter, but the self-test must not
    # bind to a particular onboarding migration.
    visual_catalog = parse_visual_catalog_index(_read_text(RENDERING_VISUAL_TEST_CATALOG_KT))
    expected_visual_total = len(visual_catalog)
    if expected_visual_total < 1:
        raise GateError(
            f"self-test: visual catalog index expected >=1 case, got {expected_visual_total}"
        )
    _catalog_ids = [case_id for case_id, _ in visual_catalog]
    if len(_catalog_ids) != len(set(_catalog_ids)):
        raise GateError("self-test: visual catalog has duplicate case ids")
    if any(not (case_id.strip() and suite.strip()) for case_id, suite in visual_catalog):
        raise GateError("self-test: visual catalog has a blank id/suite")

    # ---- Visual catalog index: synthetic negative cases (fail-loud) ----
    # Synthetic inputs exercise each defect path with controlled content; the
    # real-catalog checks above stay dynamic (>=1 case, non-blank id/suite,
    # unique ids), never hardcoding the live case count.
    _catalog_valid = (
        'OhosVisualTestCase(id = "compose.alpha", suite = "Compose")\n'
        'OhosVisualTestCase(id = "arkui.beta", suite = "ArkUIView")\n'
        'OhosVisualTestCase(id = "compose.gamma", suite = "Compose")\n'
    )
    if parse_visual_catalog_index(_catalog_valid) != [
        ("compose.alpha", "Compose"),
        ("arkui.beta", "ArkUIView"),
        ("compose.gamma", "Compose"),
    ]:
        raise GateError("self-test: visual catalog synthetic valid order/parse mismatch")

    def _expect_catalog_error(text: str, needle: str, what: str) -> None:
        try:
            parse_visual_catalog_index(text)
            raise GateError(f"self-test: {what} was accepted (expected GateError)")
        except GateError as error:
            if needle not in str(error):
                raise GateError(
                    f"self-test: {what} error did not mention {needle!r}: {error}"
                ) from error

    # Empty catalog: no id/suite entries at all.
    _expect_catalog_error(
        "// just comments\nval nothing = listOf()\n",
        "empty catalog",
        "empty catalog",
    )
    # Two entries with blank ids must be reported as blank-id defects, not as empty.
    _expect_catalog_error(
        'OhosVisualTestCase(id = "", suite = "Compose")\n'
        'OhosVisualTestCase(id = "", suite = "Compose")\n',
        "empty/blank id",
        "blank id",
    )
    # Blank suite on a non-blank id.
    _expect_catalog_error(
        'OhosVisualTestCase(id = "compose.delta", suite = "   ")\n',
        "empty/blank suite",
        "blank suite",
    )
    # Duplicate case id must list the duplicated id.
    _expect_catalog_error(
        'OhosVisualTestCase(id = "compose.dup", suite = "Compose")\n'
        'OhosVisualTestCase(id = "compose.dup", suite = "Compose")\n',
        "duplicate case ids",
        "duplicate id",
    )
    _expect_catalog_error(
        'OhosVisualTestCase(id = "compose.dup", suite = "Compose")\n'
        'OhosVisualTestCase(id = "compose.dup", suite = "Compose")\n',
        "compose.dup",
        "duplicate id listing",
    )
    # id/suite count mismatch: two ids, one suite.
    _expect_catalog_error(
        'OhosVisualTestCase(id = "compose.one", suite = "Compose")\n'
        'OhosVisualTestCase(id = "compose.two")\n',
        "id/suite count mismatch",
        "count mismatch",
    )

    # ---- Quarantine parsing (fail-loud) ----
    if read_quarantine_ids("") != set():
        raise GateError("self-test: empty quarantine path should yield empty set")
    with tempfile.NamedTemporaryFile("w", suffix=".md", delete=False) as qf:
        qf.write("# Quarantine\n\n")
        qf.write("- `compose.upstream.box.resized` reason: flaky golden; owner: ui; remove when: rererecorded\n")
        qf.write("- `arkui.touch.target` reason: input flake; owner: interop; remove when: stabilized\n")
        qf.write("Free-form prose bullet without a backticked id is ignored.\n")
        qf_path = qf.name
    try:
        ids = read_quarantine_ids(qf_path)
        if ids != {"compose.upstream.box.resized", "arkui.touch.target"}:
            raise GateError(f"self-test: quarantine parse mismatch, got {ids}")
    finally:
        _trash_path(qf_path)
    with tempfile.NamedTemporaryFile("w", suffix=".md", delete=False) as bad_qf:
        bad_qf.write("- `unterminated id without closing backtick\n")
        bad_qf_path = bad_qf.name
    try:
        read_quarantine_ids(bad_qf_path)
        raise GateError("self-test: malformed quarantine entry was accepted")
    except GateError as error:
        if "Malformed quarantine entry" not in str(error):
            raise
    finally:
        _trash_path(bad_qf_path)

    # ---- should_skip_visual_case predicate ----
    class _FakeArgs:
        visual_suite = "Compose"
        visual_case_filter = ""
        quarantine_ids = {"compose.upstream.box.resized"}
    if not should_skip_visual_case("compose.upstream.box.resized", "Compose", _FakeArgs()):
        raise GateError("self-test: quarantine skip failed")
    if not should_skip_visual_case("arkui.touch.target", "ArkUIView", _FakeArgs()):
        raise GateError("self-test: suite skip failed")
    if should_skip_visual_case("compose.color.blocks", "Compose", _FakeArgs()):
        raise GateError("self-test: non-matching case was skipped")

    # ---- HAP artifact authenticity/provenance ----
    with _trashed_temp_dir("compose-ohos-hap-selection.") as temp_dir:
        selection_dir = Path(os.path.realpath(temp_dir))
        signed = selection_dir / "main-signed.hap"
        unsigned = selection_dir / "main-unsigned.hap"
        signed.write_bytes(b"stale signed")
        build_start_ns = time.time_ns()
        os.utime(signed, ns=(build_start_ns - 1_000_000, build_start_ns - 1_000_000))
        unsigned.write_bytes(b"fresh unsigned")
        os.utime(unsigned, ns=(build_start_ns + 1_000_000, build_start_ns + 1_000_000))
        selected, signing_status = select_fresh_hap_output(
            "main",
            signed,
            unsigned,
            build_start_ns,
        )
        if selected != unsigned or signing_status != "unsigned":
            raise GateError("self-test: stale signed HAP shadowed fresh unsigned HAP")
        try:
            select_fresh_hap_output(
                "main",
                selection_dir / "missing-main-signed.hap",
                selection_dir / "missing-main-unsigned.hap",
                build_start_ns,
            )
            raise GateError("self-test: missing current main HAP was accepted")
        except GateError as error:
            if "missing current main HAP was accepted" in str(error):
                raise

        hap_root = selection_dir / "hap-root"
        main_unsigned = (
            hap_root
            / "entry/build/default/outputs/default/entry-default-unsigned.hap"
        )
        test_unsigned = (
            hap_root
            / "entry/build/default/outputs/ohosTest/entry-ohosTest-unsigned.hap"
        )
        main_unsigned.parent.mkdir(parents=True)
        test_unsigned.parent.mkdir(parents=True)
        capture_start_ns = time.time_ns()
        module_json = json.dumps(
            {"app": {"bundleName": "org.example.selftest"}}
        )
        with zipfile.ZipFile(main_unsigned, "w") as hap:
            hap.writestr("module.json", module_json)
            hap.writestr("libs/arm64-v8a/libkn.so", b"kn")
            hap.writestr("libs/arm64-v8a/libskikobridge.so", b"bridge")
        with zipfile.ZipFile(test_unsigned, "w") as hap:
            hap.writestr("module.json", module_json)
        os.utime(
            main_unsigned,
            ns=(capture_start_ns + 1_000_000, capture_start_ns + 1_000_000),
        )
        os.utime(
            test_unsigned,
            ns=(capture_start_ns + 1_000_000, capture_start_ns + 1_000_000),
        )
        capture_fresh_hap_artifacts(
            hap_root,
            "skia",
            capture_start_ns,
            "ui",
            "debug",
            "both",
        )
        manifest_path = (
            hap_root / "entry/build/ohos-test-artifacts/skia/manifest.json"
        )
        bundle_name, captured_artifacts = load_hap_artifact_manifest(
            hap_root,
            "skia",
            "ui",
            "debug",
            "both",
        )
        if (
            bundle_name != "org.example.selftest"
            or {artifact.role for artifact in captured_artifacts} != {"main", "test"}
        ):
            raise GateError("self-test: HAP capture/manifest lost bundle or roles")
        for bad_configuration in (
            ("fusion-renderer", "ui", "debug", "both"),
            ("skia", "all", "debug", "both"),
            ("skia", "ui", "release", "both"),
            ("skia", "ui", "debug", "fusion-renderer"),
        ):
            try:
                load_hap_artifact_manifest(hap_root, *bad_configuration)
                raise GateError(
                    "self-test: mismatched HAP manifest configuration was accepted"
                )
            except GateError as error:
                if "mismatched HAP manifest configuration was accepted" in str(error):
                    raise

        build_report_dir = selection_dir / "build-report"
        report_artifacts, provenance = archive_hap_provenance_for_report(
            build_report_dir,
            "skia",
            bundle_name,
            captured_artifacts,
            "ui",
            "debug",
            "both",
            "custom",
            True,
        )
        if (
            len(report_artifacts) != len(captured_artifacts)
            or {item["path"] for item in provenance["nativeLibraries"]}
            != {
                "libs/arm64-v8a/libkn.so",
                "libs/arm64-v8a/libskikobridge.so",
            }
            or {item["signing"]["status"] for item in provenance["haps"]} != {"unsigned"}
        ):
            raise GateError("self-test: backend HAP archive/provenance is incomplete")
        for artifact in report_artifacts:
            if not (build_report_dir / artifact.path).is_file():
                raise GateError("self-test: immutable report HAP was not archived")
        write_ohos_test_report(
            build_report_dir,
            [
                OhosTestCaseResult(
                    name="hap_build",
                    status="PASS",
                    duration_sec=0.0,
                    gate="hap",
                    mode="build",
                    modules="ui",
                    renderer_backend="skia",
                    device="",
                )
            ],
            report_artifacts,
            provenance,
        )
        build_summary = (build_report_dir / "summary.json").read_text(
            encoding="utf-8"
        )
        for artifact in captured_artifacts:
            if artifact.sha256 not in build_summary:
                raise GateError("self-test: report lost HAP artifact hash")
        if (
            "org.example.selftest" not in build_summary
            or '"rendererBackend": "skia"' not in build_summary
        ):
            raise GateError("self-test: report lost backend/bundle provenance")
        if str(selection_dir) in build_summary:
            raise GateError("self-test: report leaked absolute temp workspace path")

        record_build_report_reference(
            hap_root,
            "skia",
            build_report_dir,
            selection_dir,
            captured_artifacts,
        )
        build_reference = load_build_report_reference(
            hap_root,
            "skia",
            selection_dir,
            captured_artifacts,
        )
        run_report_dir = selection_dir / "run-report"
        run_report_artifacts, run_provenance = archive_hap_provenance_for_report(
            run_report_dir,
            "skia",
            bundle_name,
            captured_artifacts,
            "ui",
            "debug",
            "both",
            "custom",
            False,
            build_reference,
        )
        if (
            run_report_artifacts
            or (run_report_dir / "artifacts/hap").exists()
            or run_provenance["hapStorage"]["status"]
            != "referenced-from-build-report"
            or run_provenance["hapStorage"]["buildReportReference"]["status"]
            != "available"
            or any(item["archivePath"] for item in run_provenance["haps"])
        ):
            raise GateError(
                "self-test: run report duplicated HAPs or lost build provenance"
            )

        class _ArtifactReportArgs:
            mode = "run"
            skip_hap_build = False

        if not _archives_haps_in_current_report(_ArtifactReportArgs()):
            raise GateError(
                "self-test: fresh run-mode HAP build did not own its archives"
            )
        _ArtifactReportArgs.skip_hap_build = True
        if _archives_haps_in_current_report(_ArtifactReportArgs()):
            raise GateError(
                "self-test: skip-build run attempted to duplicate HAP archives"
            )

        import ohos_hap_gate
        import ohos_hap_artifacts as _ohos_hap_artifacts

        # _load_current_hap_artifacts run-mode unsigned rejection (real unsigned manifest)
        original_hap_dir = ohos_hap_gate.HAP_DIR
        ohos_hap_gate.HAP_DIR = hap_root
        try:

            class _RunArgs:
                renderer_backend = "skia"
                modules = "ui"
                hap_build_mode = "debug"
                core_renderer_backend = "both"
                mode = "run"
                skip_hap_build = True
                tier = "custom"
                report_recorder = None

            try:
                _load_current_hap_artifacts(_RunArgs())
                raise GateError("self-test: run mode accepted unsigned HAPs")
            except GateError as error:
                if "HAP run requires signed" not in str(error):
                    raise
        finally:
            ohos_hap_gate.HAP_DIR = original_hap_dir

        # forge-must-fail: JSON-only edits to signingStatus/signerIdentitySha256
        # must fail. load re-runs the verifier and compares the leaf, so unsigned
        # HAPs cannot be promoted to signed.
        manifest_valid = manifest_path.read_text(encoding="utf-8")
        for forge_key, forge_value, sentinel in (
            ("signingStatus", "signed", "self-test: forged signingStatus was accepted"),
            ("signerIdentitySha256", "a" * 64, "self-test: forged signerIdentitySha256 was accepted"),
        ):
            forged = json.loads(manifest_valid)
            for entry in forged["artifacts"]:
                entry[forge_key] = forge_value
            manifest_path.write_text(
                json.dumps(forged, indent=2, sort_keys=True) + "\n",
                encoding="utf-8",
            )
            try:
                load_hap_artifact_manifest(hap_root, "skia", "ui", "debug", "both")
                raise GateError(sentinel)
            except GateError as error:
                if sentinel in str(error):
                    raise
            finally:
                manifest_path.write_text(manifest_valid, encoding="utf-8")

        # manifest must not record signing paths/keys/profiles/device identifiers
        for forbidden in (
            "password",
            "profile",
            ".p7b",
            ".p12",
            ".cer",
            "secret",
            "token",
            "signingconfigpath",
            "keystorepath",
            "certificatepath",
            "keypath",
            "privatekey",
            "apikey",
            "device",
        ):
            if forbidden in manifest_valid.lower():
                raise GateError(
                    f"self-test: HAP manifest recorded sensitive material: {forbidden}"
                )
        if str(selection_dir) in manifest_valid:
            raise GateError(
                "self-test: HAP manifest leaked an absolute workspace path"
            )

        # positive signed path: controlled monkeypatch of the verifier so a
        # signed HAP carries a verified leaf certificate hash. Proves capture stores
        # signerIdentitySha256, load re-runs the verifier and compares, and run-mode
        # accepts the re-verified status.
        hap_root_signed = selection_dir / "hap-root-signed"
        main_signed_hap = (
            hap_root_signed
            / "entry/build/default/outputs/default/entry-default-signed.hap"
        )
        test_signed_hap = (
            hap_root_signed
            / "entry/build/default/outputs/ohosTest/entry-ohosTest-signed.hap"
        )
        main_signed_hap.parent.mkdir(parents=True)
        test_signed_hap.parent.mkdir(parents=True)
        signed_capture_ns = time.time_ns()
        with zipfile.ZipFile(main_signed_hap, "w") as hap:
            hap.writestr("module.json", module_json)
            hap.writestr("libs/arm64-v8a/libkn.so", b"kn")
            hap.writestr("libs/arm64-v8a/libskikobridge.so", b"bridge")
        with zipfile.ZipFile(test_signed_hap, "w") as hap:
            hap.writestr("module.json", module_json)
        os.utime(
            main_signed_hap,
            ns=(signed_capture_ns + 1_000_000, signed_capture_ns + 1_000_000),
        )
        os.utime(
            test_signed_hap,
            ns=(signed_capture_ns + 1_000_000, signed_capture_ns + 1_000_000),
        )
        original_verifier = _ohos_hap_artifacts.signer_leaf_certificate_sha256
        original_hap_dir = ohos_hap_gate.HAP_DIR

        def _patch_verifier(status="verified", leaf="a" * 64):
            _ohos_hap_artifacts.signer_leaf_certificate_sha256 = lambda path: (
                status,
                leaf,
            )

        try:
            _patch_verifier()
            capture_fresh_hap_artifacts(
                hap_root_signed,
                "skia",
                signed_capture_ns,
                "ui",
                "debug",
                "both",
            )
            signed_bundle, signed_artifacts = load_hap_artifact_manifest(
                hap_root_signed,
                "skia",
                "ui",
                "debug",
                "both",
            )
            if (
                signed_bundle != "org.example.selftest"
                or {artifact.signing_status for artifact in signed_artifacts}
                != {"signed"}
                or {
                    artifact.signer_identity_sha256
                    for artifact in signed_artifacts
                }
                != {"a" * 64}
            ):
                raise GateError(
                    "self-test: signed HAP capture/load did not recompute leaf"
                )
            ohos_hap_gate.HAP_DIR = hap_root_signed
            try:

                class _SignedRunArgs:
                    renderer_backend = "skia"
                    modules = "ui"
                    hap_build_mode = "debug"
                    core_renderer_backend = "both"
                    mode = "run"
                    skip_hap_build = True
                    tier = "custom"
                    report_recorder = None

                verified_bundle, verified_artifacts = _load_current_hap_artifacts(
                    _SignedRunArgs()
                )
                if (
                    verified_bundle != signed_bundle
                    or {
                        artifact.signing_status
                        for artifact in verified_artifacts
                    }
                    != {"signed"}
                ):
                    raise GateError(
                        "self-test: run-mode signed gate did not accept re-verified HAPs"
                    )
            finally:
                ohos_hap_gate.HAP_DIR = original_hap_dir
            # leaf hash mismatch must fail (load re-runs the verifier and compares).
            _patch_verifier(leaf="b" * 64)
            try:
                load_hap_artifact_manifest(
                    hap_root_signed, "skia", "ui", "debug", "both"
                )
                raise GateError(
                    "self-test: signer identity mismatch was not detected"
                )
            except GateError as error:
                if "signer identity mismatch was not detected" in str(error):
                    raise
            # verifier not verified must fail (no downgrade to signed).
            _patch_verifier(status="unavailable", leaf="")
            try:
                load_hap_artifact_manifest(
                    hap_root_signed, "skia", "ui", "debug", "both"
                )
                raise GateError("self-test: verifier failure was not detected")
            except GateError as error:
                if "verifier failure was not detected" in str(error):
                    raise

            # ---- install-pre re-verification regression: run_hap_gate must not reuse ----
            # cached artifacts. With a signed manifest present, force the verifier to
            # fail at run entry; run_hap_gate must raise before device connect/install.
            _patch_verifier(status="unavailable", leaf="")
            ohos_hap_gate.HAP_DIR = hap_root_signed
            connect_calls: list[str] = []
            original_connect = ohos_hap_gate.OhosHypiumDevice

            def _fake_connect(serial):
                connect_calls.append(serial)
                raise AssertionError(
                    "self-test: run_hap_gate connected device before re-verification"
                )

            try:
                ohos_hap_gate.OhosHypiumDevice = type(
                    "OhosHypiumDeviceStub", (), {"connect": staticmethod(_fake_connect)}
                )

                class _RunGateArgs:
                    renderer_backend = "skia"
                    modules = "ui"
                    hap_build_mode = "debug"
                    core_renderer_backend = "both"
                    mode = "run"
                    skip_hap_build = True
                    tier = "custom"
                    report_recorder = None
                    report_dir = None
                    hap_artifacts = signed_artifacts
                    hap_bundle_name = signed_bundle
                    golden_dir = ROOT_DIR / "compose/integration-tests/ohos-test-goldens"
                    update_goldens = False
                    golden_channel_tolerance = ""
                    golden_max_diff_pixels = ""
                    golden_max_diff_percent = ""
                    visual_suite = ""
                    visual_case_filter = ""
                    quarantine_file = ""
                    ignore_quarantine = True
                    quarantine_ids = set()
                    quarantine_entries = {}

                try:
                    ohos_hap_gate.run_hap_gate("self-test-serial", _RunGateArgs())
                    raise GateError(
                        "self-test: run_hap_gate reused cached artifacts without re-verification"
                    )
                except GateError as error:
                    if (
                        "reused cached artifacts without re-verification" in str(error)
                        or connect_calls
                    ):
                        raise
                if connect_calls:
                    raise GateError(
                        "self-test: run_hap_gate connected/installed device before verifier failure"
                    )
            finally:
                ohos_hap_gate.OhosHypiumDevice = original_connect
                ohos_hap_gate.HAP_DIR = original_hap_dir
        finally:
            _ohos_hap_artifacts.signer_leaf_certificate_sha256 = original_verifier
            ohos_hap_gate.HAP_DIR = original_hap_dir

        # hash mismatch (independent: save/corrupt/restore the archive bytes)
        corrupt_entry = json.loads(manifest_valid)["artifacts"][0]
        corrupt_archive = hap_root / Path(corrupt_entry["path"])
        original_archive_bytes = corrupt_archive.read_bytes()
        corrupt_archive.write_bytes(b"tampered")
        try:
            load_hap_artifact_manifest(hap_root, "skia", "ui", "debug", "both")
            raise GateError("self-test: hash-mismatched HAP manifest was accepted")
        except GateError as error:
            if "hash-mismatched HAP manifest was accepted" in str(error):
                raise
        finally:
            corrupt_archive.write_bytes(original_archive_bytes)

        # unsafe path rejection (independent: save/overwrite/restore the manifest)
        for unsafe_path in ("/etc/passwd", "../../etc/passwd"):
            bad_manifest = json.loads(manifest_valid)
            bad_manifest["artifacts"][0]["path"] = unsafe_path
            manifest_path.write_text(
                json.dumps(bad_manifest, indent=2, sort_keys=True) + "\n",
                encoding="utf-8",
            )
            try:
                load_hap_artifact_manifest(hap_root, "skia", "ui", "debug", "both")
                raise GateError("self-test: unsafe HAP manifest path was accepted")
            except GateError as error:
                if "unsafe HAP manifest path was accepted" in str(error):
                    raise
            finally:
                manifest_path.write_text(manifest_valid, encoding="utf-8")

        verifier_output = "\n".join(
            [
                "07-24 21:03:15.035 INFO - certificate #1 ++++++",
                "07-24 21:03:15.035 INFO - Subject: CN=Leaf",
                "07-24 21:03:15.035 INFO - Issuer: CN=Intermediate",
                "07-24 21:03:15.035 INFO - SHA256: " + ("11:" * 31) + "11",
                "07-24 21:03:15.035 INFO - certificate #2 ++++++",
                "07-24 21:03:15.035 INFO - Subject: CN=Intermediate",
                "07-24 21:03:15.035 INFO - Issuer: CN=Root",
                "07-24 21:03:15.035 INFO - SHA256: " + ("22:" * 31) + "22",
                "07-24 21:03:15.035 INFO - certificate #3 ++++++",
                "07-24 21:03:15.035 INFO - Subject: CN=Root",
                "07-24 21:03:15.035 INFO - Issuer: CN=Root",
                "07-24 21:03:15.035 INFO - SHA256: " + ("33:" * 31) + "33",
            ]
        )
        signer_identity = extract_leaf_certificate_sha256_from_verifier_output(
            verifier_output
        )
        if (
            signer_identity != "11" * 32
            or extract_leaf_certificate_sha256_from_verifier_output(verifier_output)
            != signer_identity
            or extract_leaf_certificate_sha256_from_verifier_output(
                "verify-app success without certificate details"
            )
        ):
            raise GateError(
                "self-test: leaf certificate signer identity extraction is unreliable"
            )

        # ---- invalid renderer_backend rejection ----
        for invalid_backend in ("both", "opengl", ""):
            try:
                load_hap_artifact_manifest(
                    hap_root, invalid_backend, "ui", "debug", "both"
                )
                raise GateError(
                    f"self-test: invalid renderer backend was accepted: {invalid_backend!r}"
                )
            except GateError as error:
                if f"invalid renderer backend was accepted: {invalid_backend!r}" in str(error):
                    raise

        # ---- manifest nested/non-direct path rejection ----
        # Use the real artifact filename from the valid manifest so the rejection is
        # due to the non-direct parent, not a fake digest or missing file.
        real_artifact_entry = json.loads(manifest_valid)["artifacts"][0]
        real_filename = Path(real_artifact_entry["path"]).name
        real_digest = real_artifact_entry["sha256"]
        real_role = real_artifact_entry["role"]
        real_signing_status = real_artifact_entry["signingStatus"]
        # Construct a filename the gate would accept IF the parent were correct.
        nested_child_name = f"{real_role}-{real_signing_status}-{real_digest}.hap"
        archive_parent = Path("entry/build/ohos-test-artifacts/skia")
        for nested_relative in (
            archive_parent / "sub" / nested_child_name,
            Path("entry/build/ohos-test-artifacts/skia/extra") / real_filename,
        ):
            bad_manifest = json.loads(manifest_valid)
            bad_manifest["artifacts"][0]["path"] = nested_relative.as_posix()
            manifest_path.write_text(
                json.dumps(bad_manifest, indent=2, sort_keys=True) + "\n",
                encoding="utf-8",
            )
            try:
                load_hap_artifact_manifest(hap_root, "skia", "ui", "debug", "both")
                raise GateError(
                    "self-test: nested/non-direct HAP manifest path was accepted"
                )
            except GateError as error:
                if "nested/non-direct HAP manifest path was accepted" in str(error):
                    raise
            finally:
                manifest_path.write_text(manifest_valid, encoding="utf-8")

        # ---- artifact symlink rejection (after all other load tests in this root) ----
        # Rename the real artifact to a backup name, then create a symlink at the
        # exact original filename pointing to the backup. The manifest path/digest/
        # filename all remain valid, so only the symlink check can reject it.
        symlink_entry = json.loads(manifest_valid)["artifacts"][0]
        symlink_archive = hap_root / Path(symlink_entry["path"])
        symlink_backup = symlink_archive.parent / (symlink_archive.name + ".backup")
        symlink_archive.rename(symlink_backup)
        symlink_archive.symlink_to(symlink_backup)
        try:
            load_hap_artifact_manifest(hap_root, "skia", "ui", "debug", "both")
            raise GateError("self-test: symlinked HAP artifact was accepted")
        except GateError as error:
            if "symlinked HAP artifact was accepted" in str(error):
                raise
        finally:
            if symlink_archive.is_symlink():
                _trash_path(symlink_archive)
            if symlink_backup.is_file():
                symlink_backup.rename(symlink_archive)

    # ---- Console/runtime redaction ----
    import ohos_test_common

    original_common_run = ohos_test_common.run
    try:
        ohos_test_common.run = lambda *args, **kwargs: subprocess.CompletedProcess(
            args,
            0,
            stdout="secret-serial-a\nsecret-serial-b\n",
        )
        auto_discovery_output = io.StringIO()
        try:
            with redirect_stderr(auto_discovery_output):
                resolve_device("")
            raise GateError("self-test: multiple devices were accepted")
        except GateError as error:
            if "count=2" not in str(error):
                raise
        if "secret-serial" in auto_discovery_output.getvalue():
            raise GateError("self-test: device auto-discovery leaked serials")
    finally:
        ohos_test_common.run = original_common_run

    original_common_run = ohos_test_common.run
    try:
        def fail_hdc(*args, **kwargs):
            raise subprocess.CalledProcessError(
                23,
                ["hdc", "-t", "secret-kn-serial", "shell", "probe"],
                output=(
                    f"device=secret-kn-serial workspace={ROOT_DIR} "
                    f"home={Path.home()}"
                ),
            )

        ohos_test_common.run = fail_hdc
        try:
            hdc_command("secret-kn-serial", "shell", "probe", capture=True)
            raise GateError("self-test: failing hdc command was accepted")
        except GateError as error:
            safe_error = str(error)
            if "failing hdc command was accepted" in safe_error:
                raise
            if (
                "secret-kn-serial" in safe_error
                or str(ROOT_DIR) in safe_error
                or str(Path.home()) in safe_error
                or "<DEVICE>" not in safe_error
                or "<WORKSPACE>" not in safe_error
                or "<HOME>" not in safe_error
            ):
                raise GateError(
                    "self-test: hdc failure seam leaked sensitive runtime context"
                ) from error
    finally:
        ohos_test_common.run = original_common_run

    raw_runtime_output = (
        f"hypium workspace={ROOT_DIR} home={Path.home()} "
        "device=secret-hypium-serial"
    )
    redacted_runtime_output = redact_sensitive_text(
        raw_runtime_output,
        "secret-hypium-serial",
    )
    if (
        str(ROOT_DIR) in redacted_runtime_output
        or str(Path.home()) in redacted_runtime_output
        or "secret-hypium-serial" in redacted_runtime_output
        or "<WORKSPACE>" not in redacted_runtime_output
        or "<HOME>" not in redacted_runtime_output
        or "<DEVICE>" not in redacted_runtime_output
    ):
        raise GateError("self-test: raw Hypium/console redaction is incomplete")

    # ---- Tier semantics ----
    # Every tier test starts from DELIBERATELY CONFLICTING values so the
    # override is proven unconditional: smoke must not keep the pre-filled
    # suite/filter, expanded/full must not keep a pre-filled suite/filter, and
    # custom must preserve all four user fields verbatim.
    class _TierArgs:
        tier = "custom"
        modules = "ui"
        visual_suite = ""
        visual_case_filter = ""
        quarantine_file = ""
        ignore_quarantine = False
        quarantine_ids = set()

    def _conflicting_args(tier_name: str) -> _TierArgs:
        a = _TierArgs()
        a.tier = tier_name
        # Conflicting pre-fill: would shrink smoke/expanded/full coverage if the
        # override were conditional.
        a.modules = "runtime"
        a.visual_suite = "ArkUIView"
        a.visual_case_filter = "arkui.only"
        a.ignore_quarantine = True
        return a

    smoke = _conflicting_args("smoke")
    apply_tier(smoke)
    if smoke.modules != "ui,runtime,graphics":
        raise GateError(f"self-test: smoke modules not overridden: {smoke.modules!r}")
    if smoke.visual_suite != "Compose":
        raise GateError(f"self-test: smoke visual_suite not overridden: {smoke.visual_suite!r}")
    if smoke.visual_case_filter != "":
        raise GateError(f"self-test: smoke visual_case_filter not cleared: {smoke.visual_case_filter!r}")
    if smoke.ignore_quarantine:
        raise GateError("self-test: smoke tier must set ignore_quarantine=False")
    if smoke.quarantine_file != "":
        raise GateError("self-test: smoke tier must not clear quarantine_file")

    expanded = _conflicting_args("expanded")
    apply_tier(expanded)
    if expanded.modules != "all":
        raise GateError(f"self-test: expanded modules not overridden: {expanded.modules!r}")
    if expanded.visual_suite != "":
        raise GateError(f"self-test: expanded visual_suite not cleared: {expanded.visual_suite!r}")
    if expanded.visual_case_filter != "":
        raise GateError(f"self-test: expanded visual_case_filter not cleared: {expanded.visual_case_filter!r}")
    if expanded.ignore_quarantine:
        raise GateError("self-test: expanded tier must set ignore_quarantine=False")

    full = _conflicting_args("full")
    full.quarantine_file = "/tmp/whatever.md"
    apply_tier(full)
    if full.modules != "all":
        raise GateError(f"self-test: full modules not overridden: {full.modules!r}")
    if full.visual_suite != "":
        raise GateError(f"self-test: full visual_suite not cleared: {full.visual_suite!r}")
    if full.visual_case_filter != "":
        raise GateError(f"self-test: full visual_case_filter not cleared: {full.visual_case_filter!r}")
    if not full.ignore_quarantine:
        raise GateError("self-test: full tier must set ignore_quarantine=True")
    if full.quarantine_file != "/tmp/whatever.md":
        raise GateError("self-test: full tier must not clear quarantine_file")

    custom = _TierArgs()
    custom.tier = "custom"
    custom.modules = "runtime"
    custom.visual_suite = "Compose"
    custom.visual_case_filter = "compose.color"
    custom.ignore_quarantine = True
    apply_tier(custom)
    if custom.modules != "runtime":
        raise GateError("self-test: custom tier must not override modules")
    if custom.visual_suite != "Compose":
        raise GateError("self-test: custom tier must not override visual_suite")
    if custom.visual_case_filter != "compose.color":
        raise GateError("self-test: custom tier must not override visual_case_filter")
    if not custom.ignore_quarantine:
        raise GateError("self-test: custom tier must not override ignore_quarantine")

    # ---- Independent KN tier and formal profile semantics ----
    full_kn_modules = kn_modules_for_tier("full")
    if "compose/ui/ui-graphics" not in full_kn_modules:
        raise GateError("self-test: KN full tier lost ui-graphics")
    if not set(current_mpp_ohos_test_modules()).issubset(full_kn_modules):
        raise GateError("self-test: KN full tier lost an mpp OHOS aggregate module")
    if parse_mpp_ohos_test_modules(
        '''
        val testOhosArm64Paths = listOf(
            ":compose:ui:ui-graphics",
            ":compose:material3:material3",
        )
        '''
    ) != (
        "compose/ui/ui-graphics",
        "compose/material3/material3",
    ):
        raise GateError("self-test: mpp OHOS module parser changed order or paths")
    if len(full_kn_modules) != len(set(full_kn_modules)):
        raise GateError("self-test: KN full tier contains duplicate modules")
    # Monotonic inclusion: verify the live metadata is monotonic, then exercise the
    # shrinking-failure branch via the injectable pure function so the negative path is
    # actually covered (not just the happy path on the current table).
    for previous, current in zip(KN_TIER_CHOICES, KN_TIER_CHOICES[1:]):
        prev_set = set(kn_modules_for_tier(previous))
        curr_set = set(kn_modules_for_tier(current))
        if not prev_set.issubset(curr_set):
            missing = sorted(prev_set - curr_set)
            raise GateError(
                f"self-test: KN tier {current} lost {previous} modules: {missing}"
            )
    # Negative: a tier mapping that shrinks (smoke drops a legacy module) must be
    # rejected with a message naming previous/current and the missing module.
    shrunk_smoke = tuple(
        m for m in _STATIC_KN_TIER_MODULES["smoke"] if m != "collection/collection"
    )
    shrunk_mapping = {
        "legacy": _STATIC_KN_TIER_MODULES["legacy"],
        "smoke": shrunk_smoke,
        "expanded": _STATIC_KN_TIER_MODULES["expanded"],
        "full": _STATIC_KN_TIER_MODULES["expanded"],
    }
    try:
        _verify_tier_metadata(shrunk_mapping, mpp_modules=())
        raise GateError("self-test: shrunken KN tier mapping was accepted")
    except ValueError as error:
        msg = str(error)
        if (
            "must include every legacy module" not in msg
            or "smoke" not in msg
            or "collection/collection" not in msg
        ):
            raise
    # Negative: wrong key order must name the order mismatch.
    reordered = {
        "legacy": _STATIC_KN_TIER_MODULES["legacy"],
        "expanded": _STATIC_KN_TIER_MODULES["expanded"],
        "smoke": _STATIC_KN_TIER_MODULES["smoke"],
        "full": _STATIC_KN_TIER_MODULES["expanded"],
    }
    try:
        _verify_tier_metadata(reordered, mpp_modules=())
        raise GateError("self-test: reordered KN tier keys were accepted")
    except ValueError as error:
        if "order no longer matches" not in str(error):
            raise
    # Negative: full missing an mpp module must name mpp testOhosArm64Paths.
    full_missing_mpp = {
        "legacy": _STATIC_KN_TIER_MODULES["legacy"],
        "smoke": _STATIC_KN_TIER_MODULES["smoke"],
        "expanded": _STATIC_KN_TIER_MODULES["expanded"],
        "full": _STATIC_KN_TIER_MODULES["expanded"],
    }
    try:
        _verify_tier_metadata(full_missing_mpp, mpp_modules=("compose/fake/missing-mpp",))
        raise GateError("self-test: full missing mpp module was accepted")
    except ValueError as error:
        if "missing modules from mpp testOhosArm64Paths" not in str(error):
            raise
    # Duplicate explicit KN modules must fail with a message naming the parameter.
    try:
        parse_kn_modules("compose/ui/ui-geometry,compose/ui/ui-geometry")
        raise GateError("self-test: duplicate explicit KN modules were accepted")
    except ValueError as error:
        if "--kn-modules contains duplicates" not in str(error):
            raise
    # Illegal path (traversal) must fail with a message naming the parameter.
    try:
        parse_kn_modules("compose/ui/../ui")
        raise GateError("self-test: traversal path in --kn-modules was accepted")
    except ValueError as error:
        if "--kn-modules contains invalid paths" not in str(error):
            raise
    # Empty explicit list must fail.
    try:
        parse_kn_modules("")
        raise GateError("self-test: empty --kn-modules was accepted")
    except ValueError as error:
        if "--kn-modules must select at least one module" not in str(error):
            raise
    # HAP --tier and KN --kn-tier are independent: setting one must not change the other.
    from ohos_compose_tests import parse_args as _parse_args_for_tier

    kn_only = _parse_args_for_tier(["--gate", "kn", "--mode", "build", "--kn-tier", "full"])
    if kn_only.tier != "custom":
        raise GateError("self-test: --kn-tier leaked into HAP --tier")
    if len(kn_only.kn_modules) != len(full_kn_modules):
        raise GateError("self-test: --kn-tier full did not resolve to the full module set")
    hap_only = _parse_args_for_tier(["--gate", "hap", "--mode", "build", "--tier", "smoke"])
    if hap_only.kn_tier != "legacy":
        raise GateError("self-test: HAP --tier leaked into KN --kn-tier")
    if hap_only.kn_modules != kn_modules_for_tier("legacy"):
        raise GateError("self-test: HAP --tier changed the KN module slice")
    # Explicit --kn-modules sets tier=custom and is mutually exclusive with --kn-tier.
    explicit = _parse_args_for_tier(["--gate", "kn", "--kn-modules", "compose/ui/ui-geometry"])
    if explicit.kn_tier != "custom":
        raise GateError("self-test: explicit --kn-modules did not set --kn-tier custom")
    try:
        _parse_args_for_tier(["--kn-tier", "smoke", "--kn-modules", "compose/ui/ui"])
        raise GateError("self-test: --kn-tier and --kn-modules were not mutually exclusive")
    except SystemExit:
        pass
    # Formal profile contracts.
    validate_kn_ci_profile(
        gate="kn",
        profile="presubmit",
        tier="smoke",
        mode="build",
        run_kn_native=False,
    )
    for profile in ("protected", "release"):
        validate_kn_ci_profile(
            gate="kn",
            profile=profile,
            tier="smoke",
            mode="run",
            run_kn_native=True,
        )
        # Link-only (no native execution) must be rejected so a link success cannot
        # masquerade as real device execution success.
        try:
            validate_kn_ci_profile(
                gate="kn",
                profile=profile,
                tier="smoke",
                mode="build",
                run_kn_native=False,
            )
            raise GateError(
                f"self-test: KN {profile} accepted a link-only formal gate"
            )
        except ValueError as error:
            if "--mode run --run-kn-native" not in str(error):
                raise
        # Non-smoke tier must be rejected; message names the profile+tier and points
        # to the HAP --tier full real-device gate for UI/animation/input coverage.
        try:
            validate_kn_ci_profile(
                gate="kn",
                profile=profile,
                tier="full",
                mode="run",
                run_kn_native=True,
            )
            raise GateError(
                f"self-test: KN {profile} accepted non-smoke tier"
            )
        except ValueError as error:
            if f"KN {profile} profile requires --kn-tier smoke" not in str(error):
                raise
    # presubmit must require smoke.
    try:
        validate_kn_ci_profile(
            gate="kn",
            profile="presubmit",
            tier="expanded",
            mode="build",
            run_kn_native=False,
        )
        raise GateError("self-test: KN presubmit accepted non-smoke tier")
    except ValueError as error:
        if "KN presubmit profile requires --kn-tier smoke" not in str(error):
            raise
    # --kn-ci-profile only applies when --gate includes kn.
    try:
        validate_kn_ci_profile(
            gate="hap",
            profile="presubmit",
            tier="smoke",
            mode="build",
            run_kn_native=False,
        )
        raise GateError("self-test: KN profile applied outside kn gate")
    except ValueError as error:
        if "--kn-ci-profile applies only when --gate includes kn" not in str(error):
            raise
    # formal profile misconfiguration via parse_args surfaces as a GateError.
    # protected requires --kn-tier smoke; passing --kn-tier full is now the error.
    try:
        _parse_args_for_tier(
            ["--gate", "kn", "--mode", "build", "--kn-tier", "full", "--kn-ci-profile", "protected"]
        )
        raise GateError("self-test: parse_args accepted protected profile with non-smoke tier")
    except GateError as error:
        if "KN protected profile requires --kn-tier smoke" not in str(error):
            raise
    # ---- P1#2: main() must turn config GateError into a single-line, redacted ERROR ----
    # (no Python traceback) and exit non-zero. protected+full is the misconfiguration.
    cli_result = subprocess.run(
        [
            sys.executable,
            "-c",
            "import sys; sys.path.insert(0, '.'); "
            "from ohos_compose_tests import main; sys.exit(main(["
            "'--gate','kn','--mode','build','--kn-tier','full','--kn-ci-profile','protected']))",
        ],
        cwd=str(Path(__file__).resolve().parent),
        text=True,
        errors="replace",
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=False,
    )
    if cli_result.returncode == 0:
        raise GateError(
            "self-test: main() returned zero for protected+full misconfiguration"
        )
    combined = (cli_result.stdout or "") + (cli_result.stderr or "")
    if "Traceback" in combined:
        raise GateError(
            "self-test: main() printed a Python traceback for a config error"
        )
    error_lines = [
        line for line in (cli_result.stderr or "").splitlines()
        if line.startswith("ERROR:")
    ]
    if len(error_lines) != 1:
        raise GateError(
            "self-test: main() did not emit exactly one ERROR line "
            f"(got {len(error_lines)})"
        )
    error_line = error_lines[0]
    if "KN protected profile requires --kn-tier smoke" not in error_line:
        raise GateError(
            "self-test: main() ERROR line did not name the specific fix"
        )
    # The single ERROR line must be redacted (no raw workspace/home paths leaked).
    if str(ROOT_DIR) in error_line or str(Path.home()) in error_line:
        raise GateError(
            "self-test: main() config-error line leaked a workspace/home path"
        )

    # ---- E: linker failure end-to-end through _failure_message + report + console ----
    # Proves a real linker root-cause reaches the human-readable report/ERROR, not
    # just the raw CalledProcessError. Uses _run_reported_case + recorder.write()
    # (the real report writer) + the same ERROR: redact_sensitive_text path main()
    # uses. The linker output embeds ROOT_DIR, Path.home(), and a fake device serial
    # so all three redaction dimensions are proven. No case count is hardcoded; the
    # recorder is inspected dynamically.
    import ohos_kn_gate as _gate_for_link_err
    from ohos_compose_tests import _failure_message, _run_reported_case
    from ohos_test_report import (
        OhosTestCaseResult as _LinkErrCaseResult,
        OhosTestReportRecorder as _LinkErrRecorder,
    )

    _fake_device_serial = "selftest-fake-device-7F3A"
    # Embed raw workspace path, home path, and device serial so redaction is proven.
    _linker_root_cause = (
        f"ld.lld: error: undefined symbol: OH_NativeVsync_DVSyncSwitch\n"
        f"ld.lld: error: referenced by {ROOT_DIR}/out/androidx/.../test.kexe.o\n"
        f"ld.lld: error: home={Path.home()} device={_fake_device_serial}\n"
        "ld.lld: error: undefined symbol: inflateInit2_\n"
    )
    original_link_streaming = _gate_for_link_err.run_streaming

    def _fail_streaming_with_linker_error(command, **kwargs):
        raise subprocess.CalledProcessError(
            1, command, output=_linker_root_cause,
        )

    _gate_for_link_err.run_streaming = _fail_streaming_with_linker_error
    _link_err_report_dir = Path(tempfile.mkdtemp(prefix="compose-ohos-link-err."))
    _link_err_recorder = _LinkErrRecorder(_link_err_report_dir)

    class _KnLinkErrArgs:
        mode = "build"
        kn_modules = ["compose/animation/animation-core"]
        renderer_backend = "fusion-renderer"
        gradle_arg = []
        # _run_reported_case reads args.modules for non-kn gates; not used here but kept.
        modules = "all"

    # Capture the same console path main() uses: print("ERROR: " +
    # redact_sensitive_text(_failure_message(error), serial), file=sys.stderr).
    _link_err_console_err = io.StringIO()
    _link_err_action_error: subprocess.CalledProcessError | None = None
    try:
        with redirect_stderr(_link_err_console_err):
            try:
                _run_reported_case(
                    _link_err_recorder,
                    "kn_build",
                    "kn",
                    _KnLinkErrArgs(),
                    _fake_device_serial,  # passed so the case carries a device to redact
                    lambda: _gate_for_link_err.build_kn_gate(_KnLinkErrArgs()),
                )
                raise GateError(
                    "self-test: build_kn_gate linker failure did not propagate to the reported case"
                )
            except subprocess.CalledProcessError as _caught:
                _link_err_action_error = _caught
        # _run_reported_case re-raises; main() would then print the ERROR line.
        # Reproduce that final console step here, redacting with the same device.
        if _link_err_action_error is None:
            raise GateError("self-test: linker failure error was not captured for console path")
        print(
            "ERROR: "
            + redact_sensitive_text(
                _failure_message(_link_err_action_error), _fake_device_serial
            ),
            file=_link_err_console_err,
        )
        # recorder.write() is the real report writer used by main().
        _link_err_recorder.write()
        # The recorder must have captured a FAIL case for kn_build (count not hardcoded).
        fail_cases = [
            c for c in _link_err_recorder.cases
            if isinstance(c, _LinkErrCaseResult) and c.normalized_status() == "FAIL"
        ]
        if not fail_cases:
            raise GateError(
                "self-test: linker failure did not produce a FAIL case in the recorder"
            )
        failure_message = fail_cases[0].failure_message or ""
        if (
            "undefined symbol: OH_NativeVsync_DVSyncSwitch" not in failure_message
            or "undefined symbol: inflateInit2_" not in failure_message
        ):
            raise GateError(
                "self-test: _failure_message dropped the real linker root-cause from the case"
            )
        # Console ERROR must surface the same root-cause, fully redacted.
        console_text = _link_err_console_err.getvalue()
        if (
            "ERROR:" not in console_text
            or "undefined symbol: OH_NativeVsync_DVSyncSwitch" not in console_text
            or "undefined symbol: inflateInit2_" not in console_text
            or "<WORKSPACE>" not in console_text
            or "<HOME>" not in console_text
            or "<DEVICE>" not in console_text
        ):
            raise GateError(
                "self-test: console ERROR did not surface the fully-redacted linker root-cause"
            )
        if (
            str(ROOT_DIR) in console_text
            or str(Path.home()) in console_text
            or _fake_device_serial in console_text
        ):
            raise GateError(
                "self-test: console ERROR leaked a raw workspace/home/device identifier"
            )
        # Report files (real writer) must contain the real root-cause + redaction markers.
        failures_path = _link_err_report_dir / "failures.txt"
        summary_path = _link_err_report_dir / "summary.json"
        junit_path = next(_link_err_report_dir.glob("TEST-*.xml"), None)
        if not failures_path.is_file() or not summary_path.is_file() or junit_path is None:
            raise GateError(
                "self-test: linker-failure report files were not generated"
            )
        report_text = (
            failures_path.read_text(encoding="utf-8")
            + "\n"
            + summary_path.read_text(encoding="utf-8")
            + "\n"
            + junit_path.read_text(encoding="utf-8")
        )
        if (
            "undefined symbol: OH_NativeVsync_DVSyncSwitch" not in report_text
            or "undefined symbol: inflateInit2_" not in report_text
        ):
            raise GateError(
                "self-test: report files dropped the real linker root-cause"
            )
        if (
            str(ROOT_DIR) in report_text
            or str(Path.home()) in report_text
            or _fake_device_serial in report_text
        ):
            raise GateError(
                "self-test: report files leaked a raw workspace/home/device identifier"
            )
        if (
            "<WORKSPACE>" not in report_text
            or "<HOME>" not in report_text
            or "<DEVICE>" not in report_text
        ):
            raise GateError(
                "self-test: report files did not carry the workspace/home/device redaction markers"
            )
    finally:
        _gate_for_link_err.run_streaming = original_link_streaming
        # Recoverable-delete policy: move the temp report dir to the system
        # Trash/recycle bin. Never use rmtree/unlink/rmdir (no permanent delete).
        # If no recoverable-delete command exists, _trash_path keeps the path.
        _trash_path(_link_err_report_dir)

    # Visual marker-log assertions are built DYNAMICALLY from the real catalog so
    # adding/removing a case keeps the self-test covering every id/index without a
    # Python edit. pick the first/middle/last ids for semantic (fail/timeout/
    # host-driven) synthesis; they come from the live catalog, not a hardcoded list.
    _first_id, _ = visual_catalog[0]
    _mid_idx = max(0, expected_visual_total // 2)
    _mid_id, _ = visual_catalog[_mid_idx] if expected_visual_total else (_first_id, "")
    pass_log = "\n".join(
        [
            f"VISUAL_CASES_START total={expected_visual_total}",
            *(
                f"VISUAL_CASE_PASS id={case_id} index={idx}"
                for idx, (case_id, _) in enumerate(visual_catalog)
            ),
            f"VISUAL_CASES_DONE total={expected_visual_total} passed={expected_visual_total} failed=0",
        ]
    )
    fail_log = "\n".join(
        [
            f"VISUAL_CASES_START total={expected_visual_total}",
            f"VISUAL_CASE_PASS id={_first_id} index=0",
            f"VISUAL_CASE_FAIL id={_mid_id} index={_mid_idx}",
            f"VISUAL_CASES_DONE total={expected_visual_total} passed=1 failed=1",
        ]
    )
    timeout_log = "\n".join(
        [f"VISUAL_CASES_START total={expected_visual_total}", f"VISUAL_CASE_PASS id={_first_id} index=0"]
    )
    host_driven_log = "\n".join(
        [
            f"VISUAL_CASES_CATALOG total={expected_visual_total}",
            f"VISUAL_CASES_START total=1 catalogTotal={expected_visual_total} hostDriven=true index={_mid_idx} runId=skia-{_mid_idx}-1",
            f"VISUAL_CASE_PASS id={_mid_id} index={_mid_idx}",
            f"VISUAL_CASE_DONE id={_mid_id} index={_mid_idx} passed=1 failed=0 catalogTotal={expected_visual_total}",
            f"VISUAL_CASES_DONE total=1 passed=1 failed=0 catalogTotal={expected_visual_total}",
        ]
    )
    if not check_visual_case_gate_log(pass_log, expected_visual_total):
        raise GateError("self-test: valid rendering visual test log was rejected")
    if check_visual_case_gate_log(fail_log, expected_visual_total):
        raise GateError("self-test: failed rendering visual test log was accepted")
    if check_visual_case_gate_log(timeout_log, expected_visual_total):
        raise GateError("self-test: incomplete rendering visual test log was accepted")
    if visual_case_done_total(pass_log) != expected_visual_total:
        raise GateError("self-test: rendering visual test total parser failed")
    if visual_case_catalog_total(host_driven_log) != expected_visual_total:
        raise GateError("self-test: host-driven visual catalog parser failed")
    if not visual_case_done_passed(host_driven_log, _mid_idx, _mid_id):
        raise GateError("self-test: host-driven rendering visual test done parser failed")
    if not check_render_backend_gate_log("RENDER_BACKEND id=1 name=fusion-renderer", "fusion-renderer"):
        raise GateError("self-test: valid render backend log was rejected")
    if check_render_backend_gate_log("RENDER_BACKEND id=0 name=skia", "fusion-renderer"):
        raise GateError("self-test: mismatched render backend log was accepted")
    if "Visual marker polling timed out" not in visual_failure_hint("Missing visual markers for compose.x"):
        raise GateError("self-test: visual failure hint did not identify missing marker")

    # ---- visual_failure_hint: no false-positive 'marker is missing' on PASS ----
    # A normally-emitted marker (its name appears in the log as a successful
    # emission line) must NOT trigger a 'marker is missing' hint. The hint is
    # scoped to the device-side 'Missing visual markers' lines only; a marker
    # name appearing elsewhere (a PASS emission) is not 'missing'. The fixed
    # marker names below are SYNTHETIC contract data for this self-test;
    # production reads the live device hilog and the device decides which
    # markers are missing.
    _pass_log = (
        "rendering.visual_case.compose.case.one.selected\n"
        "rendering.visual_case.compose.case.one.compose_controller_content_composed\n"
        "rendering.visual_case.compose.case.one.compose_visual_content_composed\n"
        "VISUAL_CASE_DONE id=compose.case.one index=0 passed=1 failed=0 catalogTotal=3\n"
    )
    if visual_failure_hint(_pass_log) != "":
        raise GateError(
            f"self-test: visual_failure_hint false-positive on PASS: "
            f"{visual_failure_hint(_pass_log)!r}"
        )
    _pass_arkui_log = (
        "rendering.visual_case.arkui.case.three.arkts_onAppear_event\n"
        "rendering.visual_case.arkui.case.three.arkts_visual_bounds_valid\n"
        "VISUAL_CASE_DONE id=arkui.case.three index=2 passed=1 failed=0 catalogTotal=3\n"
    )
    if "ArkUIView marker is missing" in visual_failure_hint(_pass_arkui_log):
        raise GateError("self-test: visual_failure_hint false-positive ArkUIView on PASS")
    if "Compose visual content marker is missing" in visual_failure_hint(_pass_arkui_log):
        raise GateError("self-test: visual_failure_hint false-positive compose on arkts PASS")

    # When 'Missing visual markers' explicitly lists compose_visual_content_composed,
    # the compose hint fires (and the generic timeout hint too); ArkUIView must not.
    _missing_compose = (
        "VISUAL_CASES_START total=1 catalogTotal=3 hostDriven=true index=0 runId=r1\n"
        "Missing visual markers for compose.case.one: "
        "rendering.visual_case.compose.case.one.compose_visual_content_composed\n"
    )
    _hint_compose = visual_failure_hint(_missing_compose)
    if "Compose visual content marker is missing" not in _hint_compose:
        raise GateError("self-test: visual_failure_hint missed compose missing hint")
    if "Visual marker polling timed out" not in _hint_compose:
        raise GateError("self-test: visual_failure_hint lost generic timeout hint")
    if "ArkUIView marker is missing" in _hint_compose:
        raise GateError("self-test: visual_failure_hint false ArkUIView hint on compose-only missing")

    # When 'Missing visual markers' explicitly lists an arkts_ marker, the
    # ArkUIView hint fires; compose hint must not.
    _missing_arkts = (
        "VISUAL_CASES_START total=1 catalogTotal=3 hostDriven=true index=2 runId=r2\n"
        "Missing visual markers for arkui.case.three: "
        "rendering.visual_case.arkui.case.three.arkts_onAppear_event,"
        "rendering.visual_case.arkui.case.three.arkts_visual_bounds_valid\n"
    )
    _hint_arkts = visual_failure_hint(_missing_arkts)
    if "ArkUIView marker is missing" not in _hint_arkts:
        raise GateError("self-test: visual_failure_hint missed ArkUIView missing hint")
    if "Compose visual content marker is missing" in _hint_arkts:
        raise GateError("self-test: visual_failure_hint false compose hint on arkts-only missing")

    # _missing_markers_context extracts ONLY the 'Missing visual markers' lines;
    # a marker name on a normal emission line is excluded.
    from ohos_visual_gate import _missing_markers_context as _mmc
    _mixed_log = (
        "rendering.visual_case.compose.case.one.compose_visual_content_composed\n"
        "Missing visual markers for compose.x: "
        "rendering.visual_case.compose.x.compose_visual_content_composed\n"
        "some other line\n"
    )
    if _mmc(_mixed_log) != (
        "Missing visual markers for compose.x: "
        "rendering.visual_case.compose.x.compose_visual_content_composed"
    ):
        raise GateError(
            f"self-test: _missing_markers_context did not isolate missing lines: {_mmc(_mixed_log)!r}"
        )
    if _mmc("no missing line here") != "":
        raise GateError("self-test: _missing_markers_context did not return '' for no missing line")

    class FakeHypiumDriver:
        def __init__(self):
            self.calls = []

        def install_app(self, package_path: str, options: str):
            self.calls.append(("install_app", package_path, options))
            return "success"

        def shell(self, command: str, timeout: float = 60):
            self.calls.append(("shell", command, timeout))
            return "ok"

        def pull_file(self, remote_path: str, local_path: str, timeout: int = 60):
            self.calls.append(("pull_file", remote_path, local_path, timeout))

        def touch(self, target):
            self.calls.append(("touch", target))

        def unlock(self):
            self.calls.append(("unlock",))

    fake_driver = FakeHypiumDriver()
    fake_device = OhosHypiumDevice("self-test")
    fake_device._driver = fake_driver
    fake_device.install_app(Path("/tmp/test.hap"))
    fake_device.wake_and_unlock()
    fake_device.touch(12, 34)
    fake_device.force_stop_app("bundle")
    fake_device.start_ability(
        "bundle",
        "module",
        "Ability",
        parameters={
            RENDERING_VISUAL_TEST_INDEX_PARAMETER: 3,
            RENDERING_VISUAL_TEST_RUN_ID_PARAMETER: "run-3",
        },
    )
    fake_device.run_hypium_test("bundle", "module_test", "Runner")
    fake_device.capture_lossless_png("/data/local/tmp/screen.png", Path("/tmp/screen.png"))
    if ("touch", (12, 34)) not in fake_driver.calls:
        raise GateError("self-test: Hypium touch adapter was not used")
    if not any(call[0] == "shell" and "aa force-stop bundle" in call[1] for call in fake_driver.calls):
        raise GateError("self-test: ability force-stop was not used")
    if not any(
        call[0] == "shell"
        and "aa start" in call[1]
        and "--pi composeRenderingVisualTestIndex 3" in call[1]
        and "--ps composeRenderingVisualTestRunId run-3" in call[1]
        for call in fake_driver.calls
    ):
        raise GateError("self-test: ability start parameters were not forwarded")
    if not any(call[0] == "shell" and "snapshot_display" in call[1] and "-t png" in call[1] for call in fake_driver.calls):
        raise GateError("self-test: lossless PNG screenshot backend was not used")
    if not any(call[0] == "pull_file" and call[1] == "/data/local/tmp/screen.png" for call in fake_driver.calls):
        raise GateError("self-test: Hypium pull_file adapter was not used")

    # Shell-metachar / single-quote params must be shlex-quoted so they cannot
    # inject into the device shell; the fake driver records the command but never
    # executes it (only appends to .calls and returns "ok").
    import shlex as _shlex_for_quote
    _bad_bundle = "bun;dle"
    _bad_module = "mo d"
    _bad_runner = "run'ner"
    fake_device.run_hypium_test(_bad_bundle, _bad_module, _bad_runner)
    _expected_hyp_cmd = (
        f"aa test -b {_shlex_for_quote.quote(_bad_bundle)} "
        f"-m {_shlex_for_quote.quote(_bad_module)} -s unittest "
        f"{_shlex_for_quote.quote(_bad_runner)}"
    )
    _hyp_shell_calls = [c[1] for c in fake_driver.calls if c[0] == "shell" and "aa test -b" in c[1]]
    if not _hyp_shell_calls or _hyp_shell_calls[-1] != _expected_hyp_cmd:
        raise GateError(
            f"self-test: run_hypium_test not shlex-quoted; got {_hyp_shell_calls[-1:]!r}, "
            f"expected {_expected_hyp_cmd!r}"
        )
    if " -b bun;dle " in _hyp_shell_calls[-1]:
        raise GateError("self-test: run_hypium_test left an unquoted injection token")
    _bad_remote = "/data/local/tmp/na'me;rm.png"
    fake_device.capture_lossless_png(_bad_remote, Path("/tmp/out.png"))
    _expected_png_cmd = f"snapshot_display -f {_shlex_for_quote.quote(_bad_remote)} -t png"
    _png_shell_calls = [c[1] for c in fake_driver.calls if c[0] == "shell" and "snapshot_display" in c[1]]
    if not _png_shell_calls or _png_shell_calls[-1] != _expected_png_cmd:
        raise GateError(
            f"self-test: capture_lossless_png not shlex-quoted; got {_png_shell_calls[-1:]!r}, "
            f"expected {_expected_png_cmd!r}"
        )
    # Confirm the fake driver only recorded (no real execution path exists).
    if not all(isinstance(c, tuple) and len(c) >= 1 for c in fake_driver.calls):
        raise GateError("self-test: fake driver recorded a non-tuple call")

    # ---- read_hilog_for_pid: device command is hilog -x -P <pid> only ----
    # The device must run only the cross-version compatible non-blocking,
    # PID-isolated query (hilog -x -P <pid>); no -z, no grep/tail pipe, no
    # global hilog -r clear. The host slices the last tail_lines in memory so
    # the interface stays stable regardless of device-side flag support. The
    # fixed line payloads below are SYNTHETIC contract data for this self-test;
    # production reads the live device hilog buffer dynamically and the tail
    # count is honored in host memory, never on the device.
    import shlex as _hilog_shlex

    class _HilogFakeDriver:
        def __init__(self, payload: str):
            self.calls = []
            self._payload = payload

        def shell(self, command: str, timeout: float = 60):
            self.calls.append(("shell", command, timeout))
            return self._payload

    _hilog_pid = "12345"
    _hilog_lines = [f"line-{i:04d}-VISUAL_CASE_DONE" for i in range(10)]
    _hilog_payload = "\n".join(_hilog_lines) + "\n"
    _hilog_driver = _HilogFakeDriver(_hilog_payload)
    _hilog_device = OhosHypiumDevice("self-test")
    _hilog_device._driver = _hilog_driver

    # Default tail (4000 > 10): payload shorter than tail -> returned unchanged.
    _out_default = _hilog_device.read_hilog_for_pid(_hilog_pid)
    _hilog_shell_calls = [c for c in _hilog_driver.calls if c[0] == "shell"]
    if not _hilog_shell_calls:
        raise GateError("self-test: read_hilog_for_pid did not invoke shell")
    _hilog_cmd = _hilog_shell_calls[-1][1]
    _hilog_timeout = _hilog_shell_calls[-1][2]
    # Device command: only hilog -x -P <pid>.
    if not _hilog_cmd.startswith("hilog -x -P "):
        raise GateError(
            f"self-test: read_hilog_for_pid device command not hilog -x -P <pid>: {_hilog_cmd!r}"
        )
    # No -z (cross-version compatibility: -x+-z is rejected on some systems).
    if "-z" in _hilog_cmd.split():
        raise GateError(
            f"self-test: read_hilog_for_pid device command must not carry -z: {_hilog_cmd!r}"
        )
    # No device-side pipe / grep / tail / global clear.
    if "grep" in _hilog_cmd or "tail" in _hilog_cmd or "|" in _hilog_cmd:
        raise GateError(
            f"self-test: read_hilog_for_pid must not pipe/grep/tail on device: {_hilog_cmd!r}"
        )
    _hilog_tokens = _hilog_cmd.split()
    if "-r" in _hilog_tokens:
        raise GateError(
            f"self-test: read_hilog_for_pid must not clear global hilog (-r): {_hilog_cmd!r}"
        )
    if _hilog_shlex.quote(_hilog_pid) not in _hilog_cmd:
        raise GateError(
            f"self-test: read_hilog_for_pid did not shlex-quote the pid: {_hilog_cmd!r}"
        )
    # timeout stays 30.
    if _hilog_timeout != 30:
        raise GateError(
            f"self-test: read_hilog_for_pid timeout changed: {_hilog_timeout} != 30"
        )
    # Payload below tail_lines is returned verbatim (formatting preserved).
    if _out_default != _hilog_payload:
        raise GateError(
            f"self-test: read_hilog_for_pid mutated payload below tail_lines: {_out_default!r}"
        )

    # tail_lines smaller than line count -> last N lines only, joined in host.
    _hilog_driver.calls.clear()
    _out_tail3 = _hilog_device.read_hilog_for_pid(_hilog_pid, tail_lines=3)
    _expected_tail3 = "\n".join(_hilog_lines[-3:])
    if _out_tail3 != _expected_tail3:
        raise GateError(
            f"self-test: read_hilog_for_pid tail=3 mismatch: {_out_tail3!r} != {_expected_tail3!r}"
        )
    # The same device command was issued (tail is host-side, not device-side).
    if _hilog_driver.calls[-1][1] != _hilog_cmd:
        raise GateError(
            f"self-test: read_hilog_for_pid tail changed device command: "
            f"{_hilog_driver.calls[-1][1]!r} != {_hilog_cmd!r}"
        )

    # Non-positive tail_lines -> empty string (device still queried once).
    _hilog_driver.calls.clear()
    _out_zero = _hilog_device.read_hilog_for_pid(_hilog_pid, tail_lines=0)
    if _out_zero != "":
        raise GateError(
            f"self-test: read_hilog_for_pid tail=0 must return empty, got {_out_zero!r}"
        )
    _out_neg = _hilog_device.read_hilog_for_pid(_hilog_pid, tail_lines=-7)
    if _out_neg != "":
        raise GateError(
            f"self-test: read_hilog_for_pid tail<0 must return empty, got {_out_neg!r}"
        )

    from PIL import Image

    with _trashed_temp_dir("compose-ohos-goldens.") as golden_dir, _trashed_temp_dir(
        prefix="compose-ohos-screenshots."
    ) as output_dir:
        golden_path = Path(golden_dir) / "16x16" / "sample.png"
        actual_path = Path(output_dir) / "screen.png"
        golden_path.parent.mkdir(parents=True)
        Image.new("RGB", (16, 16), "#2E7D32").save(golden_path)
        Image.new("RGB", (16, 16), "#2E7D32").save(actual_path)
        ok = run(
            [
                str(SCRIPT_DIR / "ohos_screenshot_assert.py"),
                "--actual",
                str(actual_path),
                "--golden-dir",
                golden_dir,
                "--golden-id",
                "sample",
                "--output-dir",
                output_dir,
                "--x",
                "0",
                "--y",
                "0",
                "--width",
                "16",
                "--height",
                "16",
            ],
            capture=True,
            check=False,
        )
        if ok.returncode != 0:
            raise GateError("self-test: valid screenshot golden was rejected")

        Image.new("RGB", (16, 16), "#B3261E").save(actual_path)
        bad = run(
            [
                str(SCRIPT_DIR / "ohos_screenshot_assert.py"),
                "--actual",
                str(actual_path),
                "--golden-dir",
                golden_dir,
                "--golden-id",
                "sample",
                "--output-dir",
                output_dir,
                "--x",
                "0",
                "--y",
                "0",
                "--width",
                "16",
                "--height",
                "16",
            ],
            capture=True,
            check=False,
        )
        if bad.returncode == 0:
            raise GateError("self-test: invalid screenshot golden was accepted")

        Image.new("RGB", (20, 20), "#2E7D32").save(actual_path)
        missing_screen = run(
            [
                str(SCRIPT_DIR / "ohos_screenshot_assert.py"),
                "--actual",
                str(actual_path),
                "--golden-dir",
                golden_dir,
                "--golden-id",
                "sample",
                "--output-dir",
                output_dir,
                "--x",
                "0",
                "--y",
                "0",
                "--width",
                "20",
                "--height",
                "20",
            ],
            capture=True,
            check=False,
        )
        missing_screen_output = (missing_screen.stdout or "") + (missing_screen.stderr or "")
        if missing_screen.returncode == 0 or "20x20" not in missing_screen_output:
            raise GateError("self-test: missing screen-size golden was accepted")

        golden_root = Path(golden_dir)
        shared_path = golden_root / "shared_case.png"
        Image.new("RGB", (4, 4), "#2E7D32").save(shared_path)
        shared_fusion = resolve_visual_golden_policy(
            golden_root, "shared_case", "fusion-renderer"
        )
        shared_skia = resolve_visual_golden_policy(golden_root, "shared_case", "skia")
        if (
            shared_fusion.scope != SHARED_GOLDEN_SCOPE
            or shared_fusion.selected_path != shared_path
            or shared_fusion.selected_dir != golden_root
            or shared_skia.selected_path != shared_path
            or shared_fusion.required_renderer_backends != ("fusion-renderer", "skia")
        ):
            raise GateError("self-test: shared golden did not require both renderer backends")

        screen_shared_dir = golden_root / "1216x2494"
        screen_shared_dir.mkdir()
        screen_shared_path = screen_shared_dir / "screen_shared_case.png"
        Image.new("RGB", (4, 4), "#2E7D32").save(screen_shared_path)
        screen_shared = resolve_visual_golden_policy(
            golden_root, "screen_shared_case", "fusion-renderer"
        )
        if (
            screen_shared.scope != SHARED_GOLDEN_SCOPE
            or screen_shared.selected_path != screen_shared_path
            or screen_shared.selected_dir != golden_root
        ):
            raise GateError("self-test: screen-sized shared golden was not selected")

        fusion_dir = golden_root / "fusion-renderer"
        skia_dir = golden_root / "skia"
        fusion_dir.mkdir()
        skia_dir.mkdir()
        fusion_path = fusion_dir / "backend_case.png"
        Image.new("RGB", (4, 4), "#2E7D32").save(fusion_path)
        fusion_only = resolve_visual_golden_policy(
            golden_root, "backend_case", "fusion-renderer"
        )
        skia_skipped = resolve_visual_golden_policy(golden_root, "backend_case", "skia")
        if (
            fusion_only.scope != BACKEND_GOLDEN_SCOPE
            or fusion_only.selected_path != fusion_path
            or fusion_only.required_renderer_backends != ("fusion-renderer",)
            or skia_skipped.applies_to_current_backend
        ):
            raise GateError("self-test: backend-specific golden scope was not enforced")

        fusion_screen_dir = fusion_dir / "1216x2494"
        fusion_screen_dir.mkdir()
        fusion_screen_path = fusion_screen_dir / "backend_screen_case.png"
        Image.new("RGB", (4, 4), "#2E7D32").save(fusion_screen_path)
        fusion_screen = resolve_visual_golden_policy(
            golden_root, "backend_screen_case", "fusion-renderer"
        )
        skia_screen_skipped = resolve_visual_golden_policy(
            golden_root, "backend_screen_case", "skia"
        )
        if (
            fusion_screen.scope != BACKEND_GOLDEN_SCOPE
            or fusion_screen.selected_path != fusion_screen_path
            or fusion_screen.selected_dir != fusion_dir
            or skia_screen_skipped.applies_to_current_backend
        ):
            raise GateError("self-test: screen-sized backend golden scope was not enforced")

        skia_update = resolve_visual_golden_policy(
            golden_root, "backend_case", "skia", update_goldens=True
        )
        if (
            skia_update.selected_path != skia_dir / "backend_case.png"
            or skia_update.selected_dir != skia_dir
            or skia_update.required_renderer_backends != ("skia",)
        ):
            raise GateError("self-test: update did not target the current backend golden")

        class _VisualSelectionArgs:
            golden_dir = golden_root
            renderer_backend = "skia"
            update_goldens = False
            visual_suite = ""
            visual_case_filter = ""
            quarantine_ids = set()

        selection_catalog = [
            ("shared.case", "Compose"),
            ("backend.case", "Compose"),
        ]
        runnable, skip_reasons = select_visual_case_indexes(
            selection_catalog, _VisualSelectionArgs()
        )
        if runnable != [0] or "backend.case" not in skip_reasons:
            raise GateError("self-test: Skia did not skip the Fusion-only visual case")
        _VisualSelectionArgs.renderer_backend = "fusion-renderer"
        runnable, skip_reasons = select_visual_case_indexes(
            selection_catalog, _VisualSelectionArgs()
        )
        if runnable != [0, 1] or skip_reasons:
            raise GateError("self-test: Fusion did not select shared and Fusion-only visual cases")

        skia_path = skia_dir / "backend_case.png"
        Image.new("RGB", (4, 4), "#B3261E").save(skia_path)
        skia_selected = resolve_visual_golden_policy(golden_root, "backend_case", "skia")
        if (
            skia_selected.selected_path != skia_path
            or skia_selected.required_renderer_backends != ("fusion-renderer", "skia")
        ):
            raise GateError("self-test: per-backend goldens did not select the current backend")

        update_policy = resolve_visual_golden_policy(
            golden_root, "new_case", "skia", update_goldens=True
        )
        if (
            update_policy.scope != BACKEND_GOLDEN_SCOPE
            or update_policy.selected_path != skia_dir / "new_case.png"
            or update_policy.selected_dir != skia_dir
            or update_policy.required_renderer_backends != ("skia",)
        ):
            raise GateError("self-test: new golden did not default to the current backend directory")

        try:
            resolve_visual_golden_policy(golden_root, "missing_case", "skia")
        except GateError:
            pass
        else:
            raise GateError("self-test: missing visual golden was accepted")

        Image.new("RGB", (4, 4), "#2E7D32").save(golden_root / "ambiguous_case.png")
        Image.new("RGB", (4, 4), "#2E7D32").save(
            fusion_dir / "ambiguous_case.png"
        )
        try:
            resolve_visual_golden_policy(golden_root, "ambiguous_case", "skia")
        except GateError:
            pass
        else:
            raise GateError("self-test: ambiguous visual golden placement was accepted")

    # ---- visual runId isolation: slice-based, real VISUAL_CASES_START ----
    # A run is delimited by a VISUAL_CASES_START line whose whole runId= token
    # matches exactly. Old same-PID logs (before the START) and a later run's
    # logs (at/after the next START) must be excluded from every parse/judgement.
    # No device needed; tests visual_run_log_slice + run_id_marker_seen directly.
    import ohos_visual_gate as _vg_for_runid
    from pathlib import Path as _VgPath
    _vg_serial = "selftest-fake-visual-serial-5V9"
    _vg_home = str(Path.home())
    _vg_workspace = str(ROOT_DIR)

    _old_backend_fail = (
        "RENDER_BACKEND id=0 name=skia\n"  # wrong backend (old run)
        "VISUAL_CASE_FAIL id=compose.old.fail\n"  # old-run FAIL must be ignored
        "VISUAL_GOLDEN_SAMPLE id=compose.old.golden golden=old x=0 y=0 width=4 height=4 input=false\n"
        "VISUAL_CASE_DONE id=compose.old.done index=9 passed=1 failed=0 catalogTotal=3\n"
    )
    _cur_total = 3
    _cur_run_id = "fusion-renderer-0-1700000000000"
    _current_run = (
        f"VISUAL_CASES_START total=1 catalogTotal={_cur_total} hostDriven=true index=0 runId={_cur_run_id}\n"
        "RENDER_BACKEND id=1 name=fusion-renderer\n"  # correct backend (current)
        "VISUAL_GOLDEN_SAMPLE id=compose.color.blocks golden=compose_color_blocks "
        "x=0 y=0 width=4 height=4 input=false\n"
        f"VISUAL_CASE_DONE id=compose.color.blocks index=0 passed=1 failed=0 catalogTotal={_cur_total}\n"
        f"VISUAL_CASES_DONE total=1 passed=1 failed=0 catalogTotal={_cur_total}\n"
    )
    _future_fail = (
        "VISUAL_CASES_START total=1 catalogTotal=3 hostDriven=true index=1 runId=fusion-renderer-1-1700000000001\n"
        "VISUAL_CASE_FAIL id=compose.future.fail\n"  # future-run FAIL must be ignored
    )
    # Full PID hilog: old run (no START / stale) + current START-delimited run + future run.
    _full_hilog = _old_backend_fail + _current_run + _future_fail

    # 1) slice is exactly the current run (START line through the line before the next START).
    _slice = _vg_for_runid.visual_run_log_slice(_full_hilog, _cur_run_id)
    if _slice != _current_run.strip():
        raise GateError(
            f"self-test: visual_run_log_slice did not isolate the current run: {_slice!r}"
        )
    # 2) run_id_marker_seen True only because the runId is on a START line.
    if not _vg_for_runid.run_id_marker_seen(_full_hilog, _cur_run_id):
        raise GateError("self-test: run_id_marker_seen rejected the exact current START runId")
    # 3) parsers/judgement on the slice see ONLY current-run markers.
    if _vg_for_runid.check_render_backend_gate_log(_slice, "fusion-renderer") is not True:
        raise GateError("self-test: slice did not carry the current correct backend")
    if _vg_for_runid.check_render_backend_gate_log(_slice, "skia") is not False:
        raise GateError("self-test: slice accepted the wrong backend")
    if _vg_for_runid.visual_case_catalog_total(_slice) != _cur_total:
        raise GateError("self-test: slice catalog total mismatch")
    if not _vg_for_runid.visual_case_done_passed(_slice, 0, "compose.color.blocks"):
        raise GateError("self-test: slice did not carry the current PASS")
    # 4) old-run FAIL/backend-mismatch/done and future-run FAIL must NOT surface on the slice.
    if "VISUAL_CASE_FAIL" in _slice or "compose.old" in _slice or "compose.future" in _slice:
        raise GateError("self-test: slice leaked old/future-run markers")
    if _vg_for_runid.visual_case_done_passed(_slice, 9, "compose.old.done"):
        raise GateError("self-test: slice accepted an old-run DONE")
    # 5) whole-PID-hilog parsers WOULD see the noise (proves the slice is the guard).
    if "VISUAL_CASE_FAIL" not in _full_hilog or "compose.old" not in _full_hilog:
        raise GateError("self-test: full-hilog setup lost the old/future noise")

    # --- runId only on a NON-START line must be rejected ---
    _non_start_runid = (
        "VISUAL_CASES_CATALOG total=1\n"
        f"VISUAL_CASE_DONE id=compose.x index=0 passed=1 failed=0 catalogTotal=1 runId={_cur_run_id}\n"
    )
    if _vg_for_runid.visual_run_log_slice(_non_start_runid, _cur_run_id):
        raise GateError("self-test: slice accepted a runId on a non-START line")
    if _vg_for_runid.run_id_marker_seen(_non_start_runid, _cur_run_id):
        raise GateError("self-test: run_id_marker_seen accepted a runId on a non-START line")
    # --- empty / old / prefix-similar / suffix-similar runId all rejected ---
    if _vg_for_runid.visual_run_log_slice(_full_hilog, ""):
        raise GateError("self-test: slice accepted an empty runId")
    if _vg_for_runid.run_id_marker_seen(_full_hilog, ""):
        raise GateError("self-test: run_id_marker_seen accepted an empty runId")
    if _vg_for_runid.visual_run_log_slice(_full_hilog, "fusion-renderer-0-1699999999999"):
        raise GateError("self-test: slice accepted an old runId")
    if _vg_for_runid.visual_run_log_slice(_full_hilog, _cur_run_id + "-bar"):
        raise GateError("self-test: slice accepted a suffix-similar runId")
    if _vg_for_runid.visual_run_log_slice(_full_hilog, "foo" + _cur_run_id):
        raise GateError("self-test: slice accepted a prefix-similar runId")
    # --- a second START for the same runId is not treated as a second slice ---
    # (the first START wins; the slice stops at the next START.)

    # --- persist_visual_hilog_snapshot: raw never touches disk; only redacted ---
    with _trashed_temp_dir("compose-ohos-visual-hilog.") as _vg_tmp:
        _vg_hilog_file = _VgPath(_vg_tmp) / "visual-hilog.log"
        _raw_with_secrets = (
            f"VISUAL_CASES_START total=1 catalogTotal=1 hostDriven=true index=0 runId={_cur_run_id}\n"
            f"device={_vg_serial} home={_vg_home} workspace={_vg_workspace}\n"
            "VISUAL_CASE_DONE id=compose.color.blocks index=0 passed=1 failed=0 catalogTotal=1\n"
        )
        _redacted = _vg_for_runid.persist_visual_hilog_snapshot(
            _raw_with_secrets, _vg_hilog_file, _vg_serial
        )
        _written = _vg_hilog_file.read_text(encoding="utf-8")
        if _written != _redacted:
            raise GateError("self-test: persist_visual_hilog_snapshot did not return the persisted text")
        if _vg_serial in _written or _vg_home in _written or _vg_workspace in _written:
            raise GateError("self-test: persisted visual hilog leaked raw serial/home/workspace")
        if "<DEVICE>" not in _written or "<HOME>" not in _written or "<WORKSPACE>" not in _written:
            raise GateError("self-test: persisted visual hilog missing redaction markers")
        # The redacted snapshot still carries the runId START + DONE for diagnostics.
        if f"runId={_cur_run_id}" not in _written or "VISUAL_CASE_DONE" not in _written:
            raise GateError("self-test: redacted visual hilog lost diagnostic markers")

        # --- archive_existing_visual_hilog: stale file moved aside, not deleted ---
        # A previous case reused this path and left redacted content behind. The
        # helper must rename it into obsolete/ (content intact, returned path
        # accurate) so a timeout before the new START line cannot read stale
        # content as if it were current. A new persist then recreates the original
        # path; the archive must remain untouched. No-op when the path is absent.
        _stale_content = _written
        _moved = _vg_for_runid.archive_existing_visual_hilog(_vg_hilog_file)
        if _moved is None:
            raise GateError("self-test: archive_existing_visual_hilog returned None for an existing file")
        if _vg_hilog_file.exists():
            raise GateError("self-test: archive did not move the stale hilog out of the original path")
        if not _moved.exists():
            raise GateError("self-test: archive returned a non-existent moved path")
        if _moved.parent.name != "obsolete":
            raise GateError("self-test: archive did not move into an obsolete/ sibling")
        if _moved.read_text(encoding="utf-8") != _stale_content:
            raise GateError("self-test: archive lost/altered the stale hilog content")
        # A new persist recreates the original path with current-run content; the
        # archived stale file must remain untouched.
        _new_redacted = _vg_for_runid.persist_visual_hilog_snapshot(
            _raw_with_secrets, _vg_hilog_file, _vg_serial
        )
        if not _vg_hilog_file.exists() or _vg_hilog_file.read_text(encoding="utf-8") != _new_redacted:
            raise GateError("self-test: persist did not recreate the original hilog path with current content")
        if not _moved.exists() or _moved.read_text(encoding="utf-8") != _stale_content:
            raise GateError("self-test: a new persist altered the prior archived hilog")
        # No-op when the path does not exist.
        _absent = _VgPath(_vg_tmp) / "never-existed.log"
        if _vg_for_runid.archive_existing_visual_hilog(_absent) is not None:
            raise GateError("self-test: archive returned a path for a non-existent file")

        # REAL collision retry: fix time.time_ns so candidate names are
        # predictable, pre-seed the first two candidate names (one plain file,
        # one symlink when supported) and require the archive to land on -2
        # WITHOUT overwriting either seed. Restore time_ns in finally.
        _vg_for_runid.persist_visual_hilog_snapshot(
            "device=x home=/y workspace=/z collision-seed\n", _vg_hilog_file, _vg_serial
        )
        _seed_dir = _vg_hilog_file.parent / "obsolete"
        _seed_dir.mkdir(parents=True, exist_ok=True)
        _orig_time_ns = _vg_for_runid.time.time_ns
        _vg_for_runid.time.time_ns = lambda: 424242
        try:
            _cand0 = _seed_dir / f"{_vg_hilog_file.stem}-424242{_vg_hilog_file.suffix}"
            _cand1 = _seed_dir / f"{_vg_hilog_file.stem}-424242-1{_vg_hilog_file.suffix}"
            _cand2 = _seed_dir / f"{_vg_hilog_file.stem}-424242-2{_vg_hilog_file.suffix}"
            _cand0.write_text("CAND0", encoding="utf-8")
            _sym_target = _seed_dir / "collision-symlink-target.txt"
            _sym_target.write_text("TARGET", encoding="utf-8")
            try:
                os.symlink(_sym_target, _cand1)
                _cand1_is_symlink = True
            except (OSError, NotImplementedError):
                _cand1.write_text("CAND1", encoding="utf-8")
                _cand1_is_symlink = False
            _moved2 = _vg_for_runid.archive_existing_visual_hilog(_vg_hilog_file)
            if _moved2 is None:
                raise GateError("self-test: collision archive returned None")
            if _moved2.name != _cand2.name:
                raise GateError(
                    f"self-test: collision archive landed on {_moved2.name!r}, "
                    f"expected {_cand2.name!r}"
                )
            if not _moved2.exists():
                raise GateError("self-test: collision archive did not create the -2 file")
            if _vg_hilog_file.exists():
                raise GateError("self-test: collision archive left the stale file at the original path")
            # Both pre-seeded candidates untouched (no overwrite/delete).
            if _cand0.read_text(encoding="utf-8") != "CAND0":
                raise GateError("self-test: collision archive overwrote cand0")
            if _cand1_is_symlink:
                if not _cand1.is_symlink():
                    raise GateError("self-test: collision archive broke cand1 symlink type")
                if _sym_target.read_text(encoding="utf-8") != "TARGET":
                    raise GateError("self-test: collision archive altered cand1 symlink target")
            else:
                if _cand1.read_text(encoding="utf-8") != "CAND1":
                    raise GateError("self-test: collision archive overwrote cand1")
        finally:
            _vg_for_runid.time.time_ns = _orig_time_ns

        # Broken symlink: if the platform supports symlinks, a broken symlink at
        # the hilog path must also be archived (exists() is False for a broken
        # symlink, but is_symlink() is True). Skip cleanly where unsupported.
        _sym = _VgPath(_vg_tmp) / "broken-link.log"
        try:
            os.symlink(_VgPath(_vg_tmp) / "does-not-exist", _sym)
            _supported_symlink = True
        except (OSError, NotImplementedError):
            _supported_symlink = False
        if _supported_symlink:
            if _sym.exists():
                raise GateError("self-test: broken-symlink fixture is not actually broken")
            _moved_sym = _vg_for_runid.archive_existing_visual_hilog(_sym)
            if _moved_sym is None:
                raise GateError("self-test: archive did not treat a broken symlink as stale")
            if _sym.is_symlink() or _sym.exists():
                raise GateError("self-test: archive did not move the broken symlink out of the original path")
            if not _moved_sym.is_symlink():
                raise GateError("self-test: archive did not preserve the moved symlink type")

    # ---- CLI: parse_args accepts --hap-build-mode release and repeated --gradle-arg ----
    from ohos_compose_tests import parse_args

    release_args = parse_args(
        [
            "--gate", "hap",
            "--mode", "build",
            "--hap-build-mode", "release",
            "--gradle-arg=--rerun-tasks",
            "--gradle-arg=-Pcustom.flag=true",
        ]
    )
    if release_args.hap_build_mode != "release":
        raise GateError("self-test: parse_args did not accept --hap-build-mode release")
    # DEFAULT_GRADLE_ARGS are always prepended; the two custom args must survive.
    if "--rerun-tasks" not in release_args.gradle_arg:
        raise GateError("self-test: parse_args dropped a repeated --gradle-arg value")
    if release_args.gradle_arg.count("-Pcustom.flag=true") != 1:
        raise GateError(
            "self-test: parse_args did not preserve each repeated --gradle-arg separately"
        )
    debug_default = parse_args(["--gate", "hap", "--mode", "build"])
    if debug_default.hap_build_mode != "debug":
        raise GateError("self-test: parse_args did not default --hap-build-mode to debug")
    try:
        parse_args(["--hap-build-mode", "profile"])
        raise GateError("self-test: parse_args accepted unsupported --hap-build-mode")
    except SystemExit:
        pass

    # ---- build_hap_gate: command carries --release and each gradle arg as --gradle-arg ----
    import ohos_hap_gate as _gate_for_build

    captured_commands: list[list[str]] = []
    original_run_streaming = _gate_for_build.run_streaming
    original_load = _gate_for_build._load_current_hap_artifacts

    def _capture_streaming(command, **kwargs):
        captured_commands.append(list(command))

    def _noop_load(args, record_report=True):
        return "org.example.selftest", []

    try:
        _gate_for_build.run_streaming = _capture_streaming
        _gate_for_build._load_current_hap_artifacts = _noop_load

        class _BuildHapArgs:
            modules = "ui"
            renderer_backend = "fusion-renderer"
            hap_build_mode = "release"
            gradle_arg = ["--rerun-tasks", "-Pcustom.flag=true"]
            mode = "build"
            skip_hap_build = False
            tier = "custom"
            report_recorder = None

        _gate_for_build.build_hap_gate(_BuildHapArgs())
        if not captured_commands:
            raise GateError("self-test: build_hap_gate did not invoke build_test_hap.sh")
        command = captured_commands[0]
        if "--release" not in command:
            raise GateError("self-test: build_hap_gate did not pass --release")
        gradle_arg_positions = [
            i for i, token in enumerate(command) if token == "--gradle-arg"
        ]
        if len(gradle_arg_positions) != 2:
            raise GateError(
                "self-test: build_hap_gate did not pass each gradle arg as a separate --gradle-arg"
            )
        passed_values = {command[i + 1] for i in gradle_arg_positions}
        if passed_values != {"--rerun-tasks", "-Pcustom.flag=true"}:
            raise GateError(
                "self-test: build_hap_gate gradle-arg values were not fully forwarded"
            )
        # Ensure --release appears before the --gradle-arg flags (positional ordering).
        if command.index("--release") > gradle_arg_positions[0]:
            raise GateError(
                "self-test: build_hap_gate --release must precede --gradle-arg flags"
            )
    finally:
        _gate_for_build.run_streaming = original_run_streaming
        _gate_for_build._load_current_hap_artifacts = original_load

    # ---- build_test_hap.sh: both gradlew calls use the GRADLE_ARGS array ----
    build_test_hap_text = _read_text(BUILD_TEST_HAP_SH)
    if "GRADLE_ARGS=()" not in build_test_hap_text:
        raise GateError("self-test: build_test_hap.sh must declare GRADLE_ARGS=()")
    if '--gradle-arg) GRADLE_ARGS+=("$2"); shift 2 ;;' not in build_test_hap_text:
        raise GateError("self-test: build_test_hap.sh must append to GRADLE_ARGS on --gradle-arg")
    gradle_args_expand = '${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"}'
    # Extract actual ./gradlew command lines (strip leading whitespace); the help
    # text also mentions ./gradlew, so do not count raw occurrences in the whole
    # file. Each real command line must contain the GRADLE_ARGS expansion.
    gradlew_lines = [
        stripped
        for raw in build_test_hap_text.splitlines()
        if (stripped := raw.strip()).startswith("./gradlew ")
    ]
    if len(gradlew_lines) < 2:
        raise GateError(
            "self-test: build_test_hap.sh must invoke ./gradlew at least twice"
        )
    missing = [
        line for line in gradlew_lines if gradle_args_expand not in line
    ]
    if missing:
        raise GateError(
            "self-test: build_test_hap.sh must expand GRADLE_ARGS in every ./gradlew call; "
            f"missing in: {missing[0]}"
        )

    # ---- KN runner isolation + redaction self-test (no device) ----
    # Mocks hdc_command and module_to_out_path so run_kn_gate /
    # probe_kn_native_execution run without a device or a pre-built test.kexe.
    # Covers: direct strict parsers (PID/RC whole-line; Konan summary line-tail);
    # two-module PASS;
    # two-module second-fails with rc!=0 but a parseable summary preserved on
    # the FAIL case; run coverage for 0-tests / failed>0 / failed>executed /
    # missing / malformed / duplicate-same / conflict summaries; no
    # rm/rmdir/unlink/hilog -r; hilog uses -T Konan_main + -P <pid>; probe
    # non-Permission-denied failure is bounded + redacted; missing PID/rc
    # markers carry root-cause + redaction markers and stay bounded. All
    # monkeypatches (hdc_command + module_to_out_path) are restored in one
    # finally so a later self-test section never sees the mock.
    import ohos_kn_gate as _kn_gate_for_mock

    _fake_kn_serial = "selftest-fake-kn-serial-9Z1"
    _kn_captured_commands: list[list[str]] = []
    _original_kn_hdc = _kn_gate_for_mock.hdc_command
    _original_module_to_out_path = _kn_gate_for_mock.module_to_out_path
    # Point module_to_out_path at an existing file (this very source file) so
    # run_kn_gate's `test_binary.is_file()` passes without a pre-built artifact.
    _kn_fake_binary = Path(__file__).resolve()
    _kn_gate_for_mock.module_to_out_path = lambda module: _kn_fake_binary
    import subprocess as _kn_sp

    def _expect_value_error(call, what: str) -> None:
        try:
            call()
            raise GateError(f"self-test: {what} was accepted (expected ValueError)")
        except ValueError:
            pass

    def _build_kn_run_mock(specs, probe_rc: int = 0, probe_stdout: str = ""):
        """Return a stateful hdc_command mock for a multi-module run.

        specs: per-module list of dicts {pid, rc, hilog}. The run command
        (``sh -c``) uses the current module's pid/rc; the PID-scoped hilog read
        uses the current module's hilog and then advances to the next module.
        Every command is recorded for the destructive/PID-scope assertions.
        """
        state = {"idx": 0}

        def _mock(serial: str, *args: str, capture: bool = False, check: bool = True):
            cmd = " ".join(args)
            _kn_captured_commands.append([*args])
            if "toybox_exec_probe" in cmd:
                return _kn_sp.CompletedProcess(["hdc", *args], probe_rc, stdout=probe_stdout)
            spec = specs[state["idx"]]
            if "sh -c" in cmd:
                # sh -c stdout: the module's GTest/run stdout FIRST, then the
                # PID/RC markers on independent whole lines so the strict
                # PID/RC whole-line parsers still see them cleanly. A mock
                # stdout without a trailing newline is padded so the first
                # KN_PID marker never glues onto the test output's last line.
                stdout = spec.get("stdout", "")
                if stdout and not stdout.endswith("\n"):
                    stdout += "\n"
                stdout += f"KN_PID={spec['pid']}\nKN_RC={spec['rc']}\n"
                return _kn_sp.CompletedProcess(
                    ["hdc", *args], 0,
                    stdout=stdout,
                )
            if "hilog -x -T Konan_main" in cmd:
                stdout = spec["hilog"]
                state["idx"] += 1
                return _kn_sp.CompletedProcess(["hdc", *args], 0, stdout=stdout)
            return _kn_sp.CompletedProcess(["hdc", *args], 0, stdout="")

        return _mock

    def _kn_module_names(cases):
        return [c.name for c in cases]

    class _KnRunArgs:
        kn_modules = ["collection/collection"]
        renderer_backend = "fusion-renderer"
        gradle_arg = []

    def _kn_run(specs, modules, serial=_fake_kn_serial):
        args = type("_Args", (), {})()
        args.kn_modules = list(modules)
        args.renderer_backend = "fusion-renderer"
        args.gradle_arg = []
        args.mode = "run"
        _kn_captured_commands.clear()
        _kn_gate_for_mock.hdc_command = _build_kn_run_mock(specs)
        return _kn_gate_for_mock.run_kn_gate(serial, args)

    try:
        # ===============================================================
        # A) Direct strict parser assertions (PID/RC whole-line; Konan summary
        # line-tail). No device, no mocking.
        # ===============================================================
        _parse_pid = _kn_gate_for_mock._parse_pid
        _parse_rc = _kn_gate_for_mock._parse_rc
        _parse_konan_summary = _kn_gate_for_mock._parse_konan_summary
        # Snapshot the production context-char budget so bound assertions use the
        # same source of truth as the gate, not a hardcoded 2000/3000.
        _kn_ctx_chars = _kn_gate_for_mock._KN_STDOUT_CONTEXT_CHARS

        # PID: normal + same-repeat OK; payload/illegal/conflict -> ValueError.
        if _parse_pid("KN_PID=12345\n") != "12345":
            raise GateError("self-test: _parse_pid normal failed")
        if _parse_pid("KN_PID=12345\nKN_PID=12345\n") != "12345":
            raise GateError("self-test: _parse_pid same-repeat rejected")
        _expect_value_error(lambda: _parse_pid("KN_PID=12abc\n"), "PID payload")
        _expect_value_error(lambda: _parse_pid("KN_PID=\n"), "PID empty value")
        _expect_value_error(lambda: _parse_pid("KN_PID=12345 junk\n"), "PID trailing payload")
        _expect_value_error(lambda: _parse_pid("KN_PID=111\nKN_PID=222\n"), "PID conflict")
        if _parse_pid("nothing here\n") is not None:
            raise GateError("self-test: _parse_pid returned non-None with no prefix")

        # RC: normal + same-repeat OK; payload/illegal/conflict -> ValueError.
        if _parse_rc("KN_RC=0\n") != "0":
            raise GateError("self-test: _parse_rc normal failed")
        if _parse_rc("KN_RC=-5\n") != "-5":
            raise GateError("self-test: _parse_rc negative rc failed")
        if _parse_rc("KN_RC=0\nKN_RC=0\n") != "0":
            raise GateError("self-test: _parse_rc same-repeat rejected")
        _expect_value_error(lambda: _parse_rc("KN_RC=rc\n"), "RC payload")
        _expect_value_error(lambda: _parse_rc("KN_RC=0 oops\n"), "RC trailing payload")
        _expect_value_error(lambda: _parse_rc("KN_RC=1\nKN_RC=2\n"), "RC conflict")
        if _parse_rc("no marker\n") is not None:
            raise GateError("self-test: _parse_rc returned non-None with no prefix")

        # Summary: normal + same-repeat OK; missing -> None; malformed/conflict
        # -> ValueError. Input numbers are arbitrary (no hardcoded totals).
        if _parse_konan_summary("finished: 2 tests, 0 failed\n") != (2, 0):
            raise GateError("self-test: _parse_konan_summary normal failed")
        if _parse_konan_summary(
            "finished: 7 tests, 0 failed\nfinished: 7 tests, 0 failed\n"
        ) != (7, 0):
            raise GateError("self-test: _parse_konan_summary same-repeat rejected")
        if _parse_konan_summary("no summary here\n") is not None:
            raise GateError("self-test: _parse_konan_summary missing not None")
        _expect_value_error(
            lambda: _parse_konan_summary("finished: 2 tests, 0 failures\n"),
            "summary malformed (wrong suffix)",
        )
        _expect_value_error(
            lambda: _parse_konan_summary("finished: 3 tests, 2 failed\nfinished: 4 tests, 1 failed\n"),
            "summary conflict",
        )
        # Real `hilog -x -T Konan_main -P <pid>` lines carry a time/PID/tag
        # metadata prefix; only the line TAIL payload must be the strict summary.
        # Cover prefixed normal, same-repeat-with-prefix, malformed-with-prefix,
        # and prefix conflict (bare line already covered above).
        if _parse_konan_summary(
            "0/01 08:00:00.000 123 456 D Konan_main: finished: 5 tests, 0 failed\n"
        ) != (5, 0):
            raise GateError("self-test: _parse_konan_summary rejected a prefixed summary line")
        if _parse_konan_summary(
            "0/01 08:00:00.000 123 456 D Konan_main: finished: 5 tests, 0 failed\n"
            "0/01 08:00:00.001 123 456 D Konan_main: finished: 5 tests, 0 failed\n"
        ) != (5, 0):
            raise GateError("self-test: _parse_konan_summary rejected same-repeat with prefix")
        _expect_value_error(
            lambda: _parse_konan_summary("0/01 08:00:00.000 123 456 D Konan_main: finished: 5 tests, 0 failures\n"),
            "summary malformed (prefixed, wrong suffix)",
        )
        _expect_value_error(
            lambda: _parse_konan_summary(
                "0/01 08:00:00.000 123 456 D Konan_main: finished: 5 tests, 0 failed\n"
                "0/01 08:00:00.001 123 456 D Konan_main: finished: 6 tests, 1 failed\n"
            ),
            "summary conflict (prefixed)",
        )

        # ===============================================================
        # B) Direct strict GoogleTest summary parser assertions. No device,
        # no mocking. Real GTest bracket spacing (`[  PASSED  ]`,
        # `[ RUN      ]`) and pluralization (`test`/`tests`,
        # `test case`/`test cases`, `listed below:`). Numbers are mock-only.
        # ===============================================================
        _parse_gtest_summary = _kn_gate_for_mock._parse_gtest_summary
        _gtest_failed_test_names = _kn_gate_for_mock._gtest_failed_test_names
        _gtest_failure_context = _kn_gate_for_mock._gtest_failure_context

        # all-pass: 2 tests, no skipped/failed listing -> (2, 0).
        _gtest_allpass = (
            "[==========] 2 tests from 1 test case ran. (0 ms total)\n"
            "[  PASSED  ] 2 tests.\n"
        )
        if _parse_gtest_summary(_gtest_allpass) != (2, 0):
            raise GateError("self-test: _parse_gtest_summary all-pass failed")

        # mixed: 3 tests, 1 passed + 1 skipped + 1 failed (run body + final
        # listing). Validates P+K+F == N, failed-name extraction, and the
        # failure-context fragment (failing RUN .. FAILED result, NOT the
        # earlier passing RUN).
        _gtest_mixed = (
            "[==========] Running 3 tests from 2 test cases.\n"
            "[----------] 1 test from FooTest\n"
            "[ RUN      ] FooTest.Bar\n"
            "[       OK ] FooTest.Bar (0 ms)\n"
            "[----------] 1 test from FooTest (0 ms total)\n"
            "[----------] 2 tests from BazTest\n"
            "[ RUN      ] BazTest.Qux\n"
            "[       OK ] BazTest.Qux (0 ms)\n"
            "[ RUN      ] BazTest.Fail\n"
            "[  FAILED  ] BazTest.Fail (0 ms)\n"
            "[----------] 2 tests from BazTest (0 ms total)\n"
            "[==========] 3 tests from 2 test cases ran. (1 ms total)\n"
            "[  PASSED  ] 1 test.\n"
            "[  SKIPPED ] 1 test, listed below:\n"
            "[  SKIPPED ] Foo.Skipped\n"
            " 1 SKIPPED TEST\n"
            "[  FAILED  ] 1 test, listed below:\n"
            "[  FAILED  ] BazTest.Fail\n"
            " 1 FAILED TEST\n"
        )
        if _parse_gtest_summary(_gtest_mixed) != (3, 1):
            raise GateError("self-test: _parse_gtest_summary mixed failed")
        if _gtest_failed_test_names(_gtest_mixed) != ["BazTest.Fail"]:
            raise GateError("self-test: _gtest_failed_test_names mixed failed")
        _mixed_frag = _gtest_failure_context(_gtest_mixed)
        if "[ RUN      ] BazTest.Fail" not in _mixed_frag:
            raise GateError("self-test: gtest failure context lost the failing RUN line")
        if "[  FAILED  ] BazTest.Fail (0 ms)" not in _mixed_frag:
            raise GateError("self-test: gtest failure context lost the FAILED result line")
        if "FooTest.Bar" in _mixed_frag:
            raise GateError("self-test: gtest failure context folded in a prior PASSING RUN")

        # no total: a PASSED line alone, no final `ran. (...)` total -> None.
        if _parse_gtest_summary("[  PASSED  ] 2 tests.\n") is not None:
            raise GateError("self-test: _parse_gtest_summary no-total not None")
        # running-only preamble never counts as a total -> None.
        if _parse_gtest_summary(
            "[==========] Running 3 tests from 2 test cases.\n"
        ) is not None:
            raise GateError("self-test: _parse_gtest_summary running-only not None")
        # malformed total: candidate shape but non-numeric N -> ValueError.
        _expect_value_error(
            lambda: _parse_gtest_summary(
                "[==========] abc tests from 1 test case ran. (0 ms total)\n"
                "[  PASSED  ] 1 tests.\n"
            ),
            "gtest malformed total",
        )
        # conflicting totals -> ValueError.
        _expect_value_error(
            lambda: _parse_gtest_summary(
                "[==========] 3 tests from 1 test case ran. (0 ms total)\n"
                "[==========] 4 tests from 1 test case ran. (0 ms total)\n"
                "[  PASSED  ] 1 tests.\n"
            ),
            "gtest conflict total",
        )
        # mismatch: P+K+F != N -> ValueError.
        _expect_value_error(
            lambda: _parse_gtest_summary(
                "[==========] 5 tests from 1 test case ran. (0 ms total)\n"
                "[  PASSED  ] 2 tests.\n"
                "[  FAILED  ] 1 test, listed below:\n"
            ),
            "gtest mismatch P+K+F != N",
        )
        # total present but missing required PASSED count -> ValueError.
        _expect_value_error(
            lambda: _parse_gtest_summary(
                "[==========] 5 tests from 1 test case ran. (0 ms total)\n"
            ),
            "gtest missing PASSED count",
        )
        # context: no RUN -> no failure fragment.
        if _gtest_failure_context("[  PASSED  ] 2 tests.\n") != "":
            raise GateError("self-test: gtest failure context non-empty without RUN")
        # name: no final listing header -> [].
        if _gtest_failed_test_names(_gtest_allpass) != []:
            raise GateError("self-test: _gtest_failed_test_names non-empty without listing")

        # ===============================================================
        # C) Two-module PASS: distinct PIDs, 2/0 then 7/0.
        # ===============================================================
        two_pass_modules = ("collection/collection", "compose/runtime/runtime")
        two_pass_specs = [
            {"pid": "12345", "rc": "0", "hilog": "finished: 2 tests, 0 failed"},
            {"pid": "67890", "rc": "0", "hilog": "finished: 7 tests, 0 failed"},
        ]
        pass_cases = _kn_run(two_pass_specs, two_pass_modules)
        if len(pass_cases) != 2:
            raise GateError(
                f"self-test: two-module PASS expected 2 cases, got {len(pass_cases)}"
            )
        if _kn_module_names(pass_cases) != [
            "kn_run.collection/collection",
            "kn_run.compose/runtime/runtime",
        ]:
            raise GateError(
                f"self-test: two-module PASS names mismatch: {_kn_module_names(pass_cases)}"
            )
        for idx, (exp_mod, exp_n, exp_m) in enumerate(
            (("collection/collection", 2, 0), ("compose/runtime/runtime", 7, 0))
        ):
            case = pass_cases[idx]
            if case.modules != exp_mod:
                raise GateError(f"self-test: two-module PASS modules[{idx}] mismatch")
            if case.normalized_status() != "PASS":
                raise GateError(f"self-test: two-module PASS status[{idx}] not PASS")
            if case.execution_state != "executed":
                raise GateError(f"self-test: two-module PASS state[{idx}] not executed")
            if (case.executed_test_count, case.failed_test_count) != (exp_n, exp_m):
                raise GateError(
                    f"self-test: two-module PASS counts[{idx}] = "
                    f"{case.executed_test_count}/{case.failed_test_count}, expected {exp_n}/{exp_m}"
                )

        # No rm/rmdir/unlink/hilog -r; hilog uses -T Konan_main + -P <pid>.
        for cmd in _kn_captured_commands:
            joined = " ".join(cmd)
            if re.search(r"\brm\b|\brmdir\b|\bunlink\b|hilog -r", joined):
                raise GateError(
                    f"self-test: KN runner used a destructive/global-clear command: {joined}"
                )
        hilog_cmds = [" ".join(c) for c in _kn_captured_commands if "hilog" in " ".join(c)]
        if not hilog_cmds or not all("-T Konan_main" in h and re.search(r"-P \d+", h) for h in hilog_cmds):
            raise GateError(
                "self-test: KN runner hilog does not use -T Konan_main + -P <pid>"
            )

        # ===============================================================
        # D) Two-module second fails: first PASS, second rc!=0 with a
        # parseable summary (3/2) preserved on the FAIL case.
        # ===============================================================
        fail_specs = [
            {"pid": "11111", "rc": "0", "hilog": "finished: 2 tests, 0 failed"},
            {"pid": "22222", "rc": "5", "hilog": "some test error\nfinished: 3 tests, 2 failed"},
        ]
        try:
            _kn_run(fail_specs, two_pass_modules)
            raise GateError("self-test: two-module second-fail was accepted")
        except ReportedGateError as error:
            partial = error.partial_cases
            if len(partial) != 2:
                raise GateError(
                    f"self-test: second-fail partial_cases expected 2, got {len(partial)}"
                )
            first, second = partial
            if first.name != "kn_run.collection/collection" or first.normalized_status() != "PASS":
                raise GateError("self-test: second-fail partial[0] not the first PASS case")
            if first.execution_state != "executed" or (first.executed_test_count, first.failed_test_count) != (2, 0):
                raise GateError("self-test: second-fail partial[0] lost PASS state/counts")
            if second.name != "kn_run.compose/runtime/runtime":
                raise GateError("self-test: second-fail partial[1] name mismatch")
            if second.normalized_status() != "FAIL":
                raise GateError("self-test: second-fail partial[1] not FAIL")
            if second.execution_state != "incomplete":
                raise GateError("self-test: second-fail partial[1] state not incomplete")
            if (second.executed_test_count, second.failed_test_count) != (3, 2):
                raise GateError(
                    f"self-test: second-fail partial[1] counts = "
                    f"{second.executed_test_count}/{second.failed_test_count}, expected 3/2"
                )
            msg = str(error)
            fm = second.failure_message
            if "KN module compose/runtime/runtime failed:" not in fm:
                raise GateError("self-test: second-fail failure_message missing module prefix")
            if _fake_kn_serial in msg or _fake_kn_serial in fm or str(Path.home()) in msg or str(Path.home()) in fm:
                raise GateError("self-test: second-fail leaked raw serial/home")

        # ===============================================================
        # E) Run-level coverage for the remaining summary/parse branches.
        # Each case runs a single module and inspects the FAIL case at
        # partial_cases[-1]; input numbers are arbitrary per-case.
        # ===============================================================
        single_module = ("collection/collection",)

        def _last_fail(partial):
            if not partial:
                raise GateError("self-test: run-coverage branch produced no partial case")
            return partial[-1]

        def _expect_run_fail(spec, modules, what, *, expect_counts=None, msg_has=None):
            try:
                _kn_run([spec], modules)
                raise GateError(f"self-test: {what} was accepted")
            except ReportedGateError as error:
                fail_case = _last_fail(error.partial_cases)
                if fail_case.normalized_status() != "FAIL":
                    raise GateError(f"self-test: {what} FAIL case status not FAIL")
                if fail_case.execution_state != "incomplete":
                    raise GateError(f"self-test: {what} FAIL state not incomplete")
                if expect_counts is not None:
                    if (fail_case.executed_test_count, fail_case.failed_test_count) != expect_counts:
                        raise GateError(
                            f"self-test: {what} counts = "
                            f"{fail_case.executed_test_count}/{fail_case.failed_test_count}, "
                            f"expected {expect_counts[0]}/{expect_counts[1]}"
                        )
                if msg_has is not None and msg_has not in fail_case.failure_message:
                    raise GateError(f"self-test: {what} message missing {msg_has!r}")
                if _fake_kn_serial in error.args[0] or _fake_kn_serial in fail_case.failure_message:
                    raise GateError(f"self-test: {what} leaked raw serial")

        # 0 tests executed: rc=0 but summary N=0 -> fail (N<=0).
        _expect_run_fail(
            {"pid": "301", "rc": "0", "hilog": "finished: 0 tests, 0 failed"},
            single_module, "0-tests", expect_counts=(0, 0),
        )
        # non-zero failed: rc=0, summary 4/3 -> fail (M!=0).
        _expect_run_fail(
            {"pid": "302", "rc": "0", "hilog": "3 failed\nfinished: 4 tests, 3 failed"},
            single_module, "failed>0", expect_counts=(4, 3),
        )
        # failed > executed: rc=0, summary 5/6 -> fail (M>N).
        _expect_run_fail(
            {"pid": "303", "rc": "0", "hilog": "finished: 5 tests, 6 failed"},
            single_module, "failed>executed", expect_counts=(5, 6),
        )
        # missing summary: rc=0, no summary line -> fail (counts None).
        _expect_run_fail(
            {"pid": "304", "rc": "0", "hilog": "no summary here\n"},
            single_module, "missing summary", expect_counts=(None, None),
            msg_has="did not produce a recognized Kotlin/Native or GoogleTest summary",
        )
        # malformed summary line (prefix present, wrong shape) -> ValueError.
        _expect_run_fail(
            {"pid": "305", "rc": "0", "hilog": "finished: 2 tests, 0 failures\n"},
            single_module, "malformed summary", expect_counts=(None, None),
            msg_has="malformed Konan summary",
        )
        # conflict: two summaries with different N/M -> ValueError.
        _expect_run_fail(
            {"pid": "306", "rc": "0",
             "hilog": "finished: 3 tests, 2 failed\nfinished: 4 tests, 1 failed\n"},
            single_module, "conflict summary", expect_counts=(None, None),
            msg_has="conflicting Konan summaries",
        )

        # duplicate-same summary: rc=0, two identical summaries -> PASS (run-level).
        dup_specs = [{"pid": "307", "rc": "0",
                      "hilog": "finished: 9 tests, 0 failed\nfinished: 9 tests, 0 failed\n"}]
        dup_cases = _kn_run(dup_specs, single_module)
        if len(dup_cases) != 1:
            raise GateError("self-test: duplicate-same expected 1 PASS case")
        if dup_cases[0].normalized_status() != "PASS" or (dup_cases[0].executed_test_count, dup_cases[0].failed_test_count) != (9, 0):
            raise GateError("self-test: duplicate-same PASS case lost status/counts")

        # ===============================================================
        # E2) GTest mock PASS: rc=0, clean all-pass GTest stdout, no Konan
        # hilog summary -> GTest fallback parses the stdout total. The
        # `stdout` key is carried on the sh -c command (before the PID/RC
        # markers); `hilog` is empty so the Konan parser returns None first.
        # ===============================================================
        _gtest_pass_stdout = (
            "[==========] 2 tests from 1 test case ran. (0 ms total)\n"
            "[  PASSED  ] 2 tests.\n"
        )
        gtest_pass_specs = [{"pid": "401", "rc": "0", "hilog": "",
                             "stdout": _gtest_pass_stdout}]
        gtest_pass_cases = _kn_run(gtest_pass_specs, single_module)
        if len(gtest_pass_cases) != 1:
            raise GateError("self-test: GTest mock PASS expected 1 case")
        gpc = gtest_pass_cases[0]
        if gpc.normalized_status() != "PASS":
            raise GateError("self-test: GTest mock PASS status not PASS")
        if gpc.execution_state != "executed":
            raise GateError("self-test: GTest mock PASS state not executed")
        if (gpc.executed_test_count, gpc.failed_test_count) != (2, 0):
            raise GateError(
                f"self-test: GTest mock PASS counts = "
                f"{gpc.executed_test_count}/{gpc.failed_test_count}, expected 2/0"
            )

        # ===============================================================
        # E3) GTest mock FAIL: rc!=0, a failing GTest stdout (1 failed). The
        # FAIL case must carry parsed test summary (N/M), the failed test
        # name, and the `gtest failure context:` fragment. Konan hilog is
        # empty so the GTest summary is parsed from the stdout.
        # ===============================================================
        _gtest_fail_stdout = (
            "[==========] Running 2 tests from 1 test case.\n"
            "[ RUN      ] Foo.Ok\n"
            "[       OK ] Foo.Ok (0 ms)\n"
            "[ RUN      ] Foo.Bad\n"
            "[  FAILED  ] Foo.Bad (0 ms)\n"
            "[==========] 2 tests from 1 test case ran. (0 ms total)\n"
            "[  PASSED  ] 1 test.\n"
            "[  FAILED  ] 1 test, listed below:\n"
            "[  FAILED  ] Foo.Bad\n"
            " 1 FAILED TEST\n"
        )
        gtest_fail_specs = [{"pid": "402", "rc": "1", "hilog": "",
                             "stdout": _gtest_fail_stdout}]
        try:
            _kn_run(gtest_fail_specs, single_module)
            raise GateError("self-test: GTest mock FAIL was accepted")
        except ReportedGateError as error:
            gfail = _last_fail(error.partial_cases)
            if gfail.normalized_status() != "FAIL":
                raise GateError("self-test: GTest mock FAIL status not FAIL")
            if gfail.execution_state != "incomplete":
                raise GateError("self-test: GTest mock FAIL state not incomplete")
            if (gfail.executed_test_count, gfail.failed_test_count) != (2, 1):
                raise GateError(
                    f"self-test: GTest mock FAIL counts = "
                    f"{gfail.executed_test_count}/{gfail.failed_test_count}, expected 2/1"
                )
            gfm = gfail.failure_message
            if "parsed test summary: N=2 M=1" not in gfm:
                raise GateError("self-test: GTest mock FAIL missing parsed test summary")
            if "Foo.Bad" not in gfm:
                raise GateError("self-test: GTest mock FAIL missing failed test name")
            if "gtest failure context:" not in gfm:
                raise GateError("self-test: GTest mock FAIL missing gtest failure context")
            if "[ RUN      ] Foo.Bad" not in gfm or "[  FAILED  ] Foo.Bad (0 ms)" not in gfm:
                raise GateError("self-test: GTest mock FAIL gtest fragment incomplete")
            if _fake_kn_serial in error.args[0] or _fake_kn_serial in gfm:
                raise GateError("self-test: GTest mock FAIL leaked raw serial")

        # ===============================================================
        # Probe non-Permission-denied failure: bounded + redacted detail.
        # Long noise FIRST, serial/home LAST so tail-truncation alone cannot
        # prove redaction — redact_sensitive_text is what must scrub them.
        # ===============================================================
        _fake_probe_serial = "selftest-fake-probe-serial-3C9"

        def _probe_fail_mock(serial: str, *args: str, capture: bool = False, check: bool = True):
            cmd = " ".join(args)
            _kn_captured_commands.append([*args])
            if "toybox_exec_probe" in cmd:
                stdout = ("x" * 5000) + f"probe error: device={_fake_probe_serial} home={Path.home()}"
                return _kn_sp.CompletedProcess(["hdc", *args], 1, stdout=stdout)
            return _kn_sp.CompletedProcess(["hdc", *args], 0, stdout="")

        _kn_captured_commands.clear()
        _kn_gate_for_mock.hdc_command = _probe_fail_mock
        try:
            _kn_gate_for_mock.probe_kn_native_execution(_fake_probe_serial)
            raise GateError("self-test: KN probe accepted a non-Permission-denied failure")
        except GateError as error:
            msg = str(error)
            if "native execution probe failed" not in msg:
                raise
            if _fake_probe_serial in msg or str(Path.home()) in msg:
                raise GateError("self-test: probe failure leaked raw serial/home path")
            if "<DEVICE>" not in msg or "<HOME>" not in msg:
                raise GateError("self-test: probe failure did not carry <DEVICE>/<HOME> markers")
            if len(msg) > 3000:
                raise GateError(f"self-test: probe failure message was not bounded (len={len(msg)})")

        # ===============================================================
        # Missing PID marker: long noise + serial/home at tail, no KN_PID.
        # The noise is terminated by a newline so KN_RC=0 sits on its own
        # whole line; otherwise the malformed-prefix parser would raise
        # ValueError and mask the real missing-PID root cause.
        # Bounded truncation + redaction + root-cause all hold together.
        # ===============================================================
        def _no_pid_mock(serial: str, *args: str, capture: bool = False, check: bool = True):
            cmd = " ".join(args)
            _kn_captured_commands.append([*args])
            if "sh -c" in cmd:
                stdout = ("x" * 5000) + "\nKN_RC=0\n" + f"device={_fake_kn_serial} home={Path.home()}\n"
                return _kn_sp.CompletedProcess(["hdc", *args], 0, stdout=stdout)
            return _kn_sp.CompletedProcess(["hdc", *args], 0, stdout="")

        _kn_captured_commands.clear()
        _kn_gate_for_mock.hdc_command = _no_pid_mock
        try:
            _kn_gate_for_mock.run_kn_gate(_fake_kn_serial, _KnRunArgs())
            raise GateError("self-test: KN runner accepted missing PID marker")
        except ReportedGateError as error:
            msg = error.args[0] if error.args else str(error)
            # Root cause + module prefix must survive head+tail truncation.
            if "could not capture the test process PID" not in msg:
                raise GateError("self-test: PID-missing error lost the root cause")
            if "KN module collection/collection failed:" not in msg:
                raise GateError("self-test: PID-missing error lost the module prefix")
            if "<truncated" not in msg:
                raise GateError("self-test: PID-missing error missing <truncated> marker")
            if _fake_kn_serial in msg or str(Path.home()) in msg:
                raise GateError("self-test: PID-missing error leaked raw serial/home")
            if "<DEVICE>" not in msg or "<HOME>" not in msg:
                raise GateError("self-test: PID-missing error did not carry <DEVICE>/<HOME> markers")
            if len(msg) > _kn_ctx_chars:
                raise GateError(f"self-test: PID-missing error not bounded (len={len(msg)} > {_kn_ctx_chars})")

        # ===============================================================
        # Missing rc marker: KN_PID present, no KN_RC. The noise is
        # terminated by a newline so KN_PID=55555 sits on its own whole
        # line; otherwise the malformed-prefix parser would raise ValueError
        # and mask the real missing-RC root cause.
        # ===============================================================
        def _no_rc_mock(serial: str, *args: str, capture: bool = False, check: bool = True):
            cmd = " ".join(args)
            _kn_captured_commands.append([*args])
            if "sh -c" in cmd:
                stdout = ("x" * 5000) + "\nKN_PID=55555\n" + f"device={_fake_kn_serial} home={Path.home()}\n"
                return _kn_sp.CompletedProcess(["hdc", *args], 0, stdout=stdout)
            return _kn_sp.CompletedProcess(["hdc", *args], 0, stdout="")

        _kn_captured_commands.clear()
        _kn_gate_for_mock.hdc_command = _no_rc_mock
        try:
            _kn_gate_for_mock.run_kn_gate(_fake_kn_serial, _KnRunArgs())
            raise GateError("self-test: KN runner accepted missing rc marker")
        except ReportedGateError as error:
            msg = error.args[0] if error.args else str(error)
            if "could not capture the test exit rc" not in msg:
                raise GateError("self-test: rc-missing error lost the root cause")
            if "KN module collection/collection failed:" not in msg:
                raise GateError("self-test: rc-missing error lost the module prefix")
            if "<truncated" not in msg:
                raise GateError("self-test: rc-missing error missing <truncated> marker")
            if _fake_kn_serial in msg or str(Path.home()) in msg:
                raise GateError("self-test: rc-missing error leaked raw serial/home")
            if "<DEVICE>" not in msg or "<HOME>" not in msg:
                raise GateError("self-test: rc-missing error did not carry <DEVICE>/<HOME> markers")
            if len(msg) > _kn_ctx_chars:
                raise GateError(f"self-test: rc-missing error not bounded (len={len(msg)} > {_kn_ctx_chars})")

        # ===============================================================
        # Direct _bounded_head_tail / _module_failure_message assertions:
        # an over-long detail must keep its HEAD root cause, its TAIL context,
        # an explicit <truncated> marker, the module prefix, and stay within
        # the budget — regardless of where serial/home sit in the detail.
        # ===============================================================
        # _kn_head and _kn_tail_anchor are secret-free so they survive both the
        # raw truncator and the final redaction; _kn_tail carries the raw
        # serial/home only to exercise redaction in _module_failure_message.
        _kn_head = "ROOT CAUSE: missing KN_PID marker for collection/collection"
        _kn_tail_anchor = "TAIL_CONTEXT_ANCHOR_42"
        _kn_tail = f"device={_fake_kn_serial} home={Path.home()} {_kn_tail_anchor}"
        _kn_long_detail = _kn_head + ("y" * 6000) + _kn_tail
        _kn_bounded = _kn_gate_for_mock._bounded_head_tail(_kn_long_detail, _kn_ctx_chars)
        if len(_kn_bounded) > _kn_ctx_chars:
            raise GateError(
                f"self-test: _bounded_head_tail exceeded budget (len={len(_kn_bounded)} > {_kn_ctx_chars})"
            )
        if _kn_head not in _kn_bounded:
            raise GateError("self-test: _bounded_head_tail dropped the head root cause")
        if _kn_tail_anchor not in _kn_bounded:
            raise GateError("self-test: _bounded_head_tail dropped the tail context")
        if "<truncated" not in _kn_bounded:
            raise GateError("self-test: _bounded_head_tail missing <truncated> marker")
        # _bounded_head_tail is a pure truncator (no redaction); the no-leak /
        # <DEVICE>/<HOME> contract is asserted on _module_failure_message below.

        _kn_fail_msg = _kn_gate_for_mock._module_failure_message(
            "collection/collection", _kn_long_detail, _fake_kn_serial
        )
        if len(_kn_fail_msg) > _kn_ctx_chars:
            raise GateError(
                f"self-test: _module_failure_message exceeded budget (len={len(_kn_fail_msg)} > {_kn_ctx_chars})"
            )
        if "KN module collection/collection failed:" not in _kn_fail_msg:
            raise GateError("self-test: _module_failure_message dropped the module prefix")
        if _kn_head not in _kn_fail_msg:
            raise GateError("self-test: _module_failure_message dropped the head root cause")
        if _kn_tail_anchor not in _kn_fail_msg:
            raise GateError("self-test: _module_failure_message dropped the tail context")
        if "<truncated" not in _kn_fail_msg:
            raise GateError("self-test: _module_failure_message missing <truncated> marker")
        if _fake_kn_serial in _kn_fail_msg or str(Path.home()) in _kn_fail_msg:
            raise GateError("self-test: _module_failure_message leaked raw serial/home")
        if "<DEVICE>" not in _kn_fail_msg or "<HOME>" not in _kn_fail_msg:
            raise GateError("self-test: _module_failure_message did not carry <DEVICE>/<HOME> markers")

        # ===============================================================
        # Boundary: a short serial that is shorter than "<DEVICE>" (8) but
        # still redactable (redact_sensitive_text skips device strings
        # shorter than 4 chars, so the shortest growing serial is len 4:
        # "abcd" -> "<DEVICE>", +4/token). A detail packed with that token
        # grows on redaction; redaction must run FIRST and the budget
        # allocated on the redacted length so the final message stays
        # <= _kn_ctx_chars with no leak while keeping prefix + head root
        # cause + tail anchor + marker.
        # ===============================================================
        _short_serial = "abcd"
        _short_head = "ROOT CAUSE: short-serial boundary for mod/c"
        _short_anchor = "SHORT_TAIL_ANCHOR_7"
        # 300 "device=abcd" tokens force redaction growth (abcd -> <DEVICE>, +4/token)
        # so a redaction-last order would blow past the budget.
        _short_detail = _short_head + ("device=" + _short_serial) * 300 + _short_anchor
        _short_msg = _kn_gate_for_mock._module_failure_message(
            "mod/c", _short_detail, _short_serial
        )
        if len(_short_msg) > _kn_ctx_chars:
            raise GateError(
                f"self-test: short-serial message exceeded budget (len={len(_short_msg)} > {_kn_ctx_chars})"
            )
        if "KN module mod/c failed:" not in _short_msg:
            raise GateError("self-test: short-serial message lost the module prefix")
        if _short_head not in _short_msg:
            raise GateError("self-test: short-serial message lost the head root cause")
        if _short_anchor not in _short_msg:
            raise GateError("self-test: short-serial message lost the tail anchor")
        if "<truncated" not in _short_msg:
            raise GateError("self-test: short-serial message missing <truncated> marker")
        if "device=abcd" in _short_msg:
            raise GateError("self-test: short-serial message leaked raw device token")
        if "<DEVICE>" not in _short_msg:
            raise GateError("self-test: short-serial message missing <DEVICE> marker")

        # ===============================================================
        # Boundary: _bounded_head_tail with budget<=0 or empty text must
        # strictly satisfy len(result) <= max(budget, 0); never "(empty)".
        # ===============================================================
        for _bad_budget in (-5, -1, 0):
            _bad = _kn_gate_for_mock._bounded_head_tail("any nonempty payload", _bad_budget)
            if _bad != "":
                raise GateError(
                    f"self-test: _bounded_head_tail(budget={_bad_budget}) returned non-empty {_bad!r}"
                )
            if len(_bad) > max(_bad_budget, 0):
                raise GateError(
                    f"self-test: _bounded_head_tail(budget={_bad_budget}) len={len(_bad)} > 0"
                )
        if _kn_gate_for_mock._bounded_head_tail("", _kn_ctx_chars) != "":
            raise GateError("self-test: _bounded_head_tail(empty, budget>0) returned non-empty")
        if _kn_gate_for_mock._bounded_head_tail("", 0) != "":
            raise GateError("self-test: _bounded_head_tail(empty, budget=0) returned non-empty")
        # Small budget below the marker length: hard-truncate, no marker, len<=budget.
        for _tiny_budget in (1, 2, 5, 10):
            _tiny = _kn_gate_for_mock._bounded_head_tail("abcdefghij" * 100, _tiny_budget)
            if len(_tiny) > _tiny_budget:
                raise GateError(
                    f"self-test: _bounded_head_tail(budget={_tiny_budget}) len={len(_tiny)} > {_tiny_budget}"
                )
        # Budget just above the marker: head+marker+tail, len<=budget, marker present.
        _near = _kn_gate_for_mock._bounded_head_tail("abcdefghij" * 100, 40)
        if len(_near) > 40:
            raise GateError(f"self-test: _bounded_head_tail(budget=40) len={len(_near)} > 40")
        if "<truncated" not in _near:
            raise GateError("self-test: _bounded_head_tail(budget=40) missing <truncated> marker")
    finally:
        _kn_gate_for_mock.hdc_command = _original_kn_hdc
        _kn_gate_for_mock.module_to_out_path = _original_module_to_out_path

    # ---- screenshot stale artifacts moved to obsolete (no delete) ----
    # Every branch (update / missing / matching PASS / mismatch FAIL) pre-places
    # a stale expected+diff from a previous run, then asserts BOTH were moved to
    # obsolete/ (content intact), staleArtifactsMoved= lists both paths, and the
    # output-dir root carries only that branch's current-run artifacts.
    from PIL import Image
    _GREEN = (124, 215, 50, 255)
    _RED = (179, 38, 30, 255)
    _BLUE = (33, 150, 243, 255)

    def _png(path: Path, color):
        Image.new("RGBA", (4, 4), color).save(path)

    def _place_stale(output_dir: Path, golden_id: str):
        """Pre-place a previous run's expected+diff so freshness can be tested.

        Returns the paths AND the bytes captured BEFORE the run moves them, so
        the archive check can compare byte-for-byte without re-opening the
        original (now-moved) root paths.
        """
        output_dir.mkdir(parents=True, exist_ok=True)
        stale_expected = output_dir / f"{golden_id}_expected.png"
        stale_diff = output_dir / f"{golden_id}_diff.png"
        _png(stale_expected, _RED)
        _png(stale_diff, _RED)
        return stale_expected, stale_diff, stale_expected.read_bytes(), stale_diff.read_bytes()

    def _run_assert(actual: Path, golden_dir: Path, golden_id: str, output_dir: Path, *, update=False):
        cmd = [
            str(SCRIPT_DIR / "ohos_screenshot_assert.py"),
            "--actual", str(actual),
            "--golden-dir", str(golden_dir),
            "--golden-id", golden_id,
            "--output-dir", str(output_dir),
            "--x", "0", "--y", "0", "--width", "4", "--height", "4",
        ]
        if update:
            cmd.append("--update-goldens")
        return run(cmd, capture=True, check=False)

    def _assert_moved_and_intact(output_dir: Path, golden_id: str, expected_bytes: bytes, diff_bytes: bytes):
        obsolete = output_dir / "obsolete"
        if not obsolete.is_dir():
            raise GateError("self-test: obsolete/ dir was not created")
        moved_expected = list(obsolete.glob(f"{golden_id}_expected_*.png"))
        moved_diff = list(obsolete.glob(f"{golden_id}_diff_*.png"))
        if len(moved_expected) != 1:
            raise GateError(f"self-test: expected stale not archived once: {moved_expected}")
        if len(moved_diff) != 1:
            raise GateError(f"self-test: diff stale not archived once: {moved_diff}")
        # Byte-for-byte identity against bytes captured BEFORE the run moved the
        # files. Never re-open the original (now-moved) root paths.
        if moved_expected[0].read_bytes() != expected_bytes:
            raise GateError("self-test: archived expected bytes altered")
        if moved_diff[0].read_bytes() != diff_bytes:
            raise GateError("self-test: archived diff bytes altered")
        return moved_expected[0], moved_diff[0]

    # --- branch: --update-goldens (root must not retain stale expected/diff) ---
    with _trashed_temp_dir("compose-ohos-stale-update.") as d:
        base = Path(d)
        screen_dir = base / "4x4"
        screen_dir.mkdir()
        golden = screen_dir / "update_case.png"
        actual = base / "actual.png"
        _png(golden, _BLUE); _png(actual, _GREEN)
        out = base / "out"
        se, sd, se_b, sd_b = _place_stale(out, "update_case")
        r = _run_assert(actual, base, "update_case", out, update=True)
        if r.returncode != 0:
            raise GateError("self-test: update-goldens rejected a valid screenshot")
        me, md = _assert_moved_and_intact(out, "update_case", se_b, sd_b)
        if (out / "update_case_expected.png").exists() or (out / "update_case_diff.png").exists():
            raise GateError("self-test: update left stale expected/diff in root")
        out_text = (r.stdout or "") + (r.stderr or "")
        if "staleArtifactsMoved=" not in out_text or str(me) not in out_text or str(md) not in out_text:
            raise GateError("self-test: update output missing staleArtifactsMoved with both paths")

    # --- branch: missing golden (root must not retain stale expected/diff) ---
    with _trashed_temp_dir("compose-ohos-stale-missing.") as d:
        base = Path(d)
        actual = base / "actual.png"
        _png(actual, _GREEN)
        out = base / "out"
        se, sd, se_b, sd_b = _place_stale(out, "missing_case")
        # golden-dir has no missing_case.png
        r = _run_assert(actual, base, "missing_case", out)
        if r.returncode == 0:
            raise GateError("self-test: missing-golden was accepted as PASS")
        me, md = _assert_moved_and_intact(out, "missing_case", se_b, sd_b)
        if (out / "missing_case_expected.png").exists() or (out / "missing_case_diff.png").exists():
            raise GateError("self-test: missing left stale expected/diff in root")
        out_text = (r.stdout or "") + (r.stderr or "")
        if "staleArtifactsMoved=" not in out_text or str(me) not in out_text or str(md) not in out_text:
            raise GateError("self-test: missing output missing staleArtifactsMoved with both paths")

    # --- branch: matching PASS (root: current expected, no diff) ---
    with _trashed_temp_dir("compose-ohos-stale-pass.") as d:
        base = Path(d)
        screen_dir = base / "4x4"
        screen_dir.mkdir()
        golden = screen_dir / "pass_case.png"
        actual = base / "actual.png"
        _png(golden, _GREEN); _png(actual, _GREEN)  # identical -> PASS
        out = base / "out"
        se, sd, se_b, sd_b = _place_stale(out, "pass_case")
        r = _run_assert(actual, base, "pass_case", out)
        if r.returncode != 0:
            raise GateError("self-test: matching PASS was rejected")
        me, md = _assert_moved_and_intact(out, "pass_case", se_b, sd_b)
        # PASS regenerates the current expected; root must have no diff.
        if not (out / "pass_case_expected.png").is_file():
            raise GateError("self-test: PASS did not write the current expected")
        if (out / "pass_case_diff.png").exists():
            raise GateError("self-test: PASS left a diff in root")
        out_text = (r.stdout or "") + (r.stderr or "")
        if "staleArtifactsMoved=" not in out_text or str(me) not in out_text or str(md) not in out_text:
            raise GateError("self-test: PASS output missing staleArtifactsMoved with both paths")
        if "staleDiffMoved=" in out_text:
            raise GateError("self-test: PASS output still carries the old staleDiffMoved field")

    # --- branch: mismatch FAIL (root: current expected + diff) ---
    with _trashed_temp_dir("compose-ohos-stale-fail.") as d:
        base = Path(d)
        screen_dir = base / "4x4"
        screen_dir.mkdir()
        golden = screen_dir / "fail_case.png"
        actual = base / "actual.png"
        _png(golden, _GREEN); _png(actual, _RED)  # different -> FAIL
        out = base / "out"
        se, sd, se_b, sd_b = _place_stale(out, "fail_case")
        r = _run_assert(actual, base, "fail_case", out)
        if r.returncode == 0:
            raise GateError("self-test: mismatch was accepted as PASS")
        me, md = _assert_moved_and_intact(out, "fail_case", se_b, sd_b)
        # FAIL regenerates current expected AND diff.
        if not (out / "fail_case_expected.png").is_file() or not (out / "fail_case_diff.png").is_file():
            raise GateError("self-test: FAIL did not write current expected+diff")
        out_text = (r.stdout or "") + (r.stderr or "")
        if "staleArtifactsMoved=" not in out_text or str(me) not in out_text or str(md) not in out_text:
            raise GateError("self-test: FAIL output missing staleArtifactsMoved with both paths")
        if "staleDiffMoved=" in out_text:
            raise GateError("self-test: FAIL output still carries the old staleDiffMoved field")

    # --- branch: no stale artifacts (field must still be present and empty) ---
    with _trashed_temp_dir("compose-ohos-stale-none.") as d:
        base = Path(d)
        screen_dir = base / "4x4"
        screen_dir.mkdir()
        golden = screen_dir / "none_case.png"
        actual = base / "actual.png"
        _png(golden, _GREEN); _png(actual, _GREEN)  # identical -> PASS
        out = base / "out"
        out.mkdir(parents=True, exist_ok=True)
        # No stale expected/diff pre-placed -> nothing to archive.
        r = _run_assert(actual, base, "none_case", out)
        if r.returncode != 0:
            raise GateError("self-test: no-stale PASS was rejected")
        out_text = (r.stdout or "") + (r.stderr or "")
        idx = out_text.find("staleArtifactsMoved=")
        if idx < 0:
            raise GateError("self-test: no-stale output missing the staleArtifactsMoved field")
        # The field value runs until whitespace/end; it must be empty (nothing archived).
        rest = out_text[idx + len("staleArtifactsMoved="):]
        value = rest.split()[0] if rest.split() else ""
        if value != "":
            raise GateError(f"self-test: no-stale staleArtifactsMoved value not empty: {value!r}")
        if (out / "obsolete").is_dir():
            raise GateError("self-test: no-stale created an obsolete/ dir (nothing to archive)")
        if (out / "none_case_diff.png").exists():
            raise GateError("self-test: no-stale PASS left a diff in root")
        if not (out / "none_case_expected.png").is_file():
            raise GateError("self-test: no-stale PASS did not write the current expected")
        if "staleDiffMoved=" in out_text:
            raise GateError("self-test: no-stale output still carries the old staleDiffMoved field")

    # ---- HAP gate regression: real run_hap_gate mock (zero-runnable + mid-cycle) ----
    # Exercises the REAL run_hap_gate (and real select_visual_case_indexes)
    # end-to-end with all device/artifact/catalog/golden/visual-runner deps
    # mocked. The whole OhosHypiumDevice module global is swapped for a Fake
    # class with a connect() classmethod; the real OhosHypiumDevice class
    # (and its connect classmethod) is never mutated. All originals are
    # captured BEFORE the try so a mid-setup failure cannot UnboundLocalError
    # the finally. Golden policy is patched only at the already-imported
    # ohos_hap_gate reference; ohos_visual_goldens is never imported/mutated.
    # A _trashed_temp_dir supplies a non-None report_dir so Hypium/visual
    # output lands in a controlled dir (no run_hap_gate-internal mkstemp/mkdtemp).
    import ohos_hap_gate as _hap_gate_for_mock
    from types import SimpleNamespace

    _fake_hap_serial = "selftest-fake-hap-serial-4D8"
    _hap_catalog = [
        ("compose.case.one", "Compose"),
        ("compose.case.two", "Compose"),
        ("arkui.case.three", "ArkUIView"),
    ]
    _hypium_output = (
        "OHOS_REPORT_STATUS: test=snapshot.read_observer_sees_reads\n"
        "OHOS_REPORT_STATUS_CODE: 0\n"
        "Tests run: 1, Failure: 0, Error: 0, Pass: 1\n"
        "TestFinished-ResultCode: 0\n"
    )
    _hap_bundle = "org.example.selftest"
    _hap_artifacts = [
        SimpleNamespace(role="main", path=Path("/fake/main.hap")),
        SimpleNamespace(role="test", path=Path("/fake/test.hap")),
    ]

    class _FakeDevice:
        serial = _fake_hap_serial
        def __enter__(self): return self
        def __exit__(self, *a): pass
        def wake_and_unlock(self): pass
        def keep_screen_on(self, interval_seconds: float = 10.0) -> None: pass
        def run_hypium_test(self, bundle, module, runner): return _hypium_output

    class _FakeOhosHypiumDevice:
        """Stand-in module global exposing connect() as a classmethod.

        The real OhosHypiumDevice class (and its real connect classmethod) is
        never mutated — only this module-global reference is swapped and restored.
        connect() records the report_dir it was passed so the self-test can assert
        the harness forwarded the controlled hypium subdir (and did not let the
        device fall back to a hidden mkdtemp).
        """
        received_report_dir = None

        @classmethod
        def connect(cls, serial, report_dir=None):
            cls.received_report_dir = report_dir
            return _FakeDevice()

    # All originals captured up front so the finally always has values to restore.
    _orig_load = _hap_gate_for_mock._load_current_hap_artifacts
    _orig_ohos_device = _hap_gate_for_mock.OhosHypiumDevice
    _orig_install = _hap_gate_for_mock.install_hap
    _orig_parse_catalog = _hap_gate_for_mock.parse_visual_catalog_index
    _orig_read_text = _hap_gate_for_mock._read_text
    _orig_should_run = _hap_gate_for_mock.should_run_hap_visual_gate
    _orig_read_q = _hap_gate_for_mock.read_quarantine_ids
    _orig_run_host = _hap_gate_for_mock.run_host_driven_rendering_visual_test
    _orig_hap_golden = _hap_gate_for_mock.resolve_visual_golden_policy

    def _apply_hap_mocks():
        _hap_gate_for_mock._load_current_hap_artifacts = lambda args, record_report=True: (_hap_bundle, _hap_artifacts)
        _hap_gate_for_mock.OhosHypiumDevice = _FakeOhosHypiumDevice
        _hap_gate_for_mock.install_hap = lambda device, hap: None
        _hap_gate_for_mock.should_run_hap_visual_gate = lambda modules: True
        _hap_gate_for_mock.read_quarantine_ids = lambda path: set()
        _hap_gate_for_mock.parse_visual_catalog_index = lambda text: _hap_catalog
        _hap_gate_for_mock._read_text = lambda path: "dummy"
        _hap_gate_for_mock.resolve_visual_golden_policy = lambda *a, **k: SimpleNamespace(
            applies_to_current_backend=True,
            selected_path=Path("/fake/golden.png"),
            scope="shared",
            required_renderer_backends=("fusion-renderer", "skia"),
        )

    def _assert_no_leak(cases, error, where):
        msg = error.args[0] if getattr(error, "args", None) else str(error)
        if _fake_hap_serial in msg or str(Path.home()) in msg:
            raise GateError(f"self-test: {where} error leaked raw serial/home")
        for c in cases:
            fm = c.failure_message or ""
            if _fake_hap_serial in fm or str(Path.home()) in fm:
                raise GateError(f"self-test: {where} case leaked raw serial/home")

    try:
        _apply_hap_mocks()
        with _trashed_temp_dir("compose-ohos-hap-gate-regression.") as _hap_report_dir:
            # ===== zero-runnable: visual_suite matches nothing =====
            class _ZeroArgs:
                report_dir = Path(_hap_report_dir)
                skip_hap_build = True
                mode = "run"
                modules = "ui"
                renderer_backend = "fusion-renderer"
                hap_build_mode = "debug"
                core_renderer_backend = "both"
                tier = "custom"
                golden_dir = ROOT_DIR / "compose/integration-tests/ohos-test-goldens"
                update_goldens = False
                visual_suite = "NonExistentSuite"
                visual_case_filter = ""
                quarantine_file = ""
                ignore_quarantine = False
                golden_channel_tolerance = ""
                golden_max_diff_pixels = ""
                golden_max_diff_percent = ""
                gradle_arg = []
                report_recorder = None
                hap_bundle_name = _hap_bundle
                hap_artifacts = _hap_artifacts

            try:
                _hap_gate_for_mock.run_hap_gate(_fake_hap_serial, _ZeroArgs())
                raise GateError("self-test: run_hap_gate zero-runnable did not fail")
            except ReportedGateError as error:
                cases = error.partial_cases
                passes = [c for c in cases if c.normalized_status() == "PASS"]
                skips = [c for c in cases if c.normalized_status() == "SKIP"]
                fails = [c for c in cases if c.normalized_status() == "FAIL"]
                # Exactly 1 Hypium PASS.
                if [c.name for c in passes] != ["hypium.snapshot.read_observer_sees_reads"]:
                    raise GateError(
                        f"self-test: zero-runnable PASS set mismatch: {[c.name for c in passes]}"
                    )
                # Exactly 3 visual SKIPs in catalog order.
                if [c.name for c in skips] != [
                    "visual.compose.case.one",
                    "visual.compose.case.two",
                    "visual.arkui.case.three",
                ]:
                    raise GateError(
                        f"self-test: zero-runnable SKIP set mismatch: {[c.name for c in skips]}"
                    )
                # Exactly 1 selection FAIL.
                if [c.name for c in fails] != ["visual.selection"]:
                    raise GateError(
                        f"self-test: zero-runnable FAIL set mismatch: {[c.name for c in fails]}"
                    )
                # No extra/duplicate cases: 5 total, all distinct.
                names = [c.name for c in cases]
                if len(names) != len(set(names)):
                    raise GateError(f"self-test: zero-runnable duplicate case names: {names}")
                if len(cases) != 5:
                    raise GateError(
                        f"self-test: zero-runnable expected exactly 5 cases, got {len(cases)}: {names}"
                    )
                _assert_no_leak(cases, error, "zero-runnable")
                # connect() must have received the controlled hypium report subdir
                # (not None) so the device did not create a hidden temp report dir.
                if _FakeOhosHypiumDevice.received_report_dir != Path(_hap_report_dir) / "hypium":
                    raise GateError(
                        f"self-test: zero-runnable connect did not receive the controlled "
                        f"hypium subdir: {_FakeOhosHypiumDevice.received_report_dir!r}"
                    )

            # ===== mid-cycle: first visual case passes, second fails =====
            # Reset the recorded report_dir so the mid-cycle connect-forwarding
            # assertion is independently valid (not inherited from zero-runnable).
            _FakeOhosHypiumDevice.received_report_dir = None
            _host_call_indices: list[int] = []
            def _mock_run_host(device, index, args, screenshot_dir, hilog_file):
                _host_call_indices.append(index)
                if index == 0:
                    return SimpleNamespace(case_id="compose.case.one", catalog_total=3)
                raise GateError("visual gate timeout for compose.case.two")
            _hap_gate_for_mock.run_host_driven_rendering_visual_test = _mock_run_host

            class _MidArgs:
                report_dir = Path(_hap_report_dir)
                skip_hap_build = True
                mode = "run"
                modules = "ui"
                renderer_backend = "fusion-renderer"
                hap_build_mode = "debug"
                core_renderer_backend = "both"
                tier = "custom"
                golden_dir = ROOT_DIR / "compose/integration-tests/ohos-test-goldens"
                update_goldens = False
                visual_suite = "Compose"
                visual_case_filter = ""
                quarantine_file = ""
                ignore_quarantine = False
                golden_channel_tolerance = ""
                golden_max_diff_pixels = ""
                golden_max_diff_percent = ""
                gradle_arg = []
                report_recorder = None
                hap_bundle_name = _hap_bundle
                hap_artifacts = _hap_artifacts

            try:
                _hap_gate_for_mock.run_hap_gate(_fake_hap_serial, _MidArgs())
                raise GateError("self-test: run_hap_gate mid-cycle did not fail")
            except ReportedGateError as error:
                cases = error.partial_cases
                names = [c.name for c in cases]
                expected = [
                    "hypium.snapshot.read_observer_sees_reads",
                    "visual.compose.case.one",
                    "visual.arkui.case.three",
                    "visual.compose.case.two",
                ]
                if names != expected:
                    raise GateError(
                        f"self-test: mid-cycle case set/order mismatch: {names} != {expected}"
                    )
                status_by_name = {c.name: c.normalized_status() for c in cases}
                if status_by_name["hypium.snapshot.read_observer_sees_reads"] != "PASS":
                    raise GateError("self-test: mid-cycle Hypium case not PASS")
                if status_by_name["visual.compose.case.one"] != "PASS":
                    raise GateError("self-test: mid-cycle compose.case.one not PASS")
                if status_by_name["visual.arkui.case.three"] != "SKIP":
                    raise GateError("self-test: mid-cycle arkui.case.three not SKIP")
                if status_by_name["visual.compose.case.two"] != "FAIL":
                    raise GateError("self-test: mid-cycle compose.case.two not FAIL")
                if len(names) != len(set(names)):
                    raise GateError(f"self-test: mid-cycle duplicate case names: {names}")
                if len(cases) != 4:
                    raise GateError(
                        f"self-test: mid-cycle expected exactly 4 cases, got {len(cases)}: {names}"
                    )
                # Host runner must be invoked only for index 0 and 1 (not 2).
                if _host_call_indices != [0, 1]:
                    raise GateError(
                        f"self-test: mid-cycle host runner call indices mismatch: {_host_call_indices} != [0, 1]"
                    )
                _assert_no_leak(cases, error, "mid-cycle")
                if _FakeOhosHypiumDevice.received_report_dir != Path(_hap_report_dir) / "hypium":
                    raise GateError(
                        f"self-test: mid-cycle connect did not receive the controlled "
                        f"hypium subdir: {_FakeOhosHypiumDevice.received_report_dir!r}"
                    )

            # ===== Hypium-fails / visual-continues contract =====
            # When _validate_hypium_summary raises, run_hap_gate must NOT short-
            # circuit: it must keep running every runnable visual/golden case, then
            # fail the overall gate with partial_cases carrying BOTH the Hypium
            # PASS/FAIL/summary results AND the visual PASS/SKIP/FAIL results. Case
            # names stay disjoint (hypium.* vs visual.*); the Hypium failure is
            # never swallowed or converted to SKIP/PASS. This block also verifies
            # the modules-without-visual path still fails immediately and skips the
            # visual runner entirely. The fixed case ids, the 2/1/1 summary numbers
            # and the catalog tuples below are SYNTHETIC contract data that exist
            # only to drive this self-test; the production gate never hard-codes
            # real case ids or counts — it reads the catalog and the Hypium summary
            # dynamically at run time.
            _orig_fake_run_hypium = _FakeDevice.run_hypium_test
            _hypium_fail_output = (
                "OHOS_REPORT_STATUS: test=snapshot.read_observer_sees_reads\n"
                "OHOS_REPORT_STATUS_CODE: 0\n"
                "OHOS_REPORT_STATUS: test=state.mutableStateOf_update_value\n"
                "OHOS_REPORT_STATUS_CODE: 2\n"
                "Tests run: 2, Failure: 1, Error: 0, Pass: 1\n"
                "TestFinished-ResultCode: 0\n"
            )
            _FakeDevice.run_hypium_test = lambda self, bundle, module, runner: _hypium_fail_output

            def _all_pass_run_host(device, index, args, screenshot_dir, hilog_file):
                _host_call_indices.append(index)
                return SimpleNamespace(
                    case_id=_hap_catalog[index][0], catalog_total=len(_hap_catalog)
                )

            def _first_pass_second_fail_run_host(device, index, args, screenshot_dir, hilog_file):
                _host_call_indices.append(index)
                if index == 0:
                    return SimpleNamespace(
                        case_id=_hap_catalog[index][0], catalog_total=len(_hap_catalog)
                    )
                raise GateError("visual gate timeout for " + _hap_catalog[index][0])

            class _HypiumFailArgs:
                report_dir = Path(_hap_report_dir)
                skip_hap_build = True
                mode = "run"
                modules = "ui"
                renderer_backend = "fusion-renderer"
                hap_build_mode = "debug"
                core_renderer_backend = "both"
                tier = "custom"
                golden_dir = ROOT_DIR / "compose/integration-tests/ohos-test-goldens"
                update_goldens = False
                visual_suite = "Compose"
                visual_case_filter = ""
                quarantine_file = ""
                ignore_quarantine = False
                golden_channel_tolerance = ""
                golden_max_diff_pixels = ""
                golden_max_diff_percent = ""
                gradle_arg = []
                report_recorder = None
                hap_bundle_name = _hap_bundle
                hap_artifacts = _hap_artifacts

            # --- (a)+(b): Hypium FAIL, visual all PASS -> overall still FAIL ---
            _FakeOhosHypiumDevice.received_report_dir = None
            _host_call_indices.clear()
            _hap_gate_for_mock.run_host_driven_rendering_visual_test = _all_pass_run_host
            try:
                _hap_gate_for_mock.run_hap_gate(_fake_hap_serial, _HypiumFailArgs())
                raise GateError("self-test: hypium-fail/visual-pass did not fail")
            except ReportedGateError as error:
                cases = error.partial_cases
                names = [c.name for c in cases]
                status_by_name = {c.name: c.normalized_status() for c in cases}
                # Hypium evidence preserved: snapshot PASS, state FAIL, summary FAIL.
                if status_by_name.get("hypium.snapshot.read_observer_sees_reads") != "PASS":
                    raise GateError("self-test: hypium-fail/visual-pass lost Hypium PASS")
                if status_by_name.get("hypium.state.mutableStateOf_update_value") != "FAIL":
                    raise GateError("self-test: hypium-fail/visual-pass lost Hypium FAIL")
                if status_by_name.get("hypium.summary") != "FAIL":
                    raise GateError("self-test: hypium-fail/visual-pass lost hypium.summary FAIL")
                # Visual evidence preserved: 2 PASS (Compose cases) + 1 SKIP (ArkUIView).
                if status_by_name.get("visual.compose.case.one") != "PASS":
                    raise GateError("self-test: hypium-fail/visual-pass lost visual PASS one")
                if status_by_name.get("visual.compose.case.two") != "PASS":
                    raise GateError("self-test: hypium-fail/visual-pass lost visual PASS two")
                if status_by_name.get("visual.arkui.case.three") != "SKIP":
                    raise GateError("self-test: hypium-fail/visual-pass lost visual SKIP")
                # Contract (a): visual runner really executed after Hypium summary FAIL.
                if _host_call_indices != [0, 1]:
                    raise GateError(
                        f"self-test: hypium-fail/visual-pass host runner not executed: {_host_call_indices}"
                    )
                # No duplicate case names across both layers.
                if len(names) != len(set(names)):
                    raise GateError(f"self-test: hypium-fail/visual-pass duplicate names: {names}")
                # Contract (b): overall still FAIL (this branch only runs when raising).
                if not any(c.normalized_status() == "FAIL" for c in cases):
                    raise GateError("self-test: hypium-fail/visual-pass has no FAIL case")
                _assert_no_leak(cases, error, "hypium-fail/visual-pass")
                outer = error.args[0] if error.args else str(error)
                if "Hypium summary contract already failed" not in outer:
                    raise GateError("self-test: hypium-fail/visual-pass root cause did not name Hypium")
                if "visual gate passed" not in outer:
                    raise GateError("self-test: hypium-fail/visual-pass root cause did not state visual passed")
                if "overall gate remains failed" not in outer:
                    raise GateError("self-test: hypium-fail/visual-pass root cause did not state overall failed")
                if _FakeOhosHypiumDevice.received_report_dir != Path(_hap_report_dir) / "hypium":
                    raise GateError(
                        f"self-test: hypium-fail/visual-pass connect did not receive the "
                        f"controlled hypium subdir: {_FakeOhosHypiumDevice.received_report_dir!r}"
                    )

            # --- (c): Hypium FAIL, visual also FAIL -> both sides preserved, no dup ---
            _FakeOhosHypiumDevice.received_report_dir = None
            _host_call_indices.clear()
            _hap_gate_for_mock.run_host_driven_rendering_visual_test = _first_pass_second_fail_run_host
            try:
                _hap_gate_for_mock.run_hap_gate(_fake_hap_serial, _HypiumFailArgs())
                raise GateError("self-test: hypium-fail/visual-fail did not fail")
            except ReportedGateError as error:
                cases = error.partial_cases
                names = [c.name for c in cases]
                status_by_name = {c.name: c.normalized_status() for c in cases}
                # Hypium evidence preserved.
                if status_by_name.get("hypium.snapshot.read_observer_sees_reads") != "PASS":
                    raise GateError("self-test: hypium-fail/visual-fail lost Hypium PASS")
                if status_by_name.get("hypium.state.mutableStateOf_update_value") != "FAIL":
                    raise GateError("self-test: hypium-fail/visual-fail lost Hypium FAIL")
                if status_by_name.get("hypium.summary") != "FAIL":
                    raise GateError("self-test: hypium-fail/visual-fail lost hypium.summary FAIL")
                # Visual evidence preserved: one PASS, one SKIP, one FAIL.
                if status_by_name.get("visual.compose.case.one") != "PASS":
                    raise GateError("self-test: hypium-fail/visual-fail lost visual PASS")
                if status_by_name.get("visual.arkui.case.three") != "SKIP":
                    raise GateError("self-test: hypium-fail/visual-fail lost visual SKIP")
                if status_by_name.get("visual.compose.case.two") != "FAIL":
                    raise GateError("self-test: hypium-fail/visual-fail lost visual FAIL")
                # Both layers ran; case names disjoint across layers.
                if _host_call_indices != [0, 1]:
                    raise GateError(
                        f"self-test: hypium-fail/visual-fail host runner mismatch: {_host_call_indices}"
                    )
                if len(names) != len(set(names)):
                    raise GateError(f"self-test: hypium-fail/visual-fail duplicate names: {names}")
                _assert_no_leak(cases, error, "hypium-fail/visual-fail")
                outer = error.args[0] if error.args else str(error)
                # Human-facing root cause names both layers and the overall FAIL.
                if "Hypium summary contract already failed" not in outer:
                    raise GateError("self-test: hypium-fail/visual-fail root cause did not name Hypium")
                if "visual gate also failed" not in outer:
                    raise GateError("self-test: hypium-fail/visual-fail root cause did not name visual failure")
                if "overall gate remains failed" not in outer:
                    raise GateError("self-test: hypium-fail/visual-fail root cause did not state overall failed")
                # The visual per-case FAIL root cause must survive in the combined message.
                if "visual gate timeout for compose.case.two" not in outer:
                    raise GateError("self-test: hypium-fail/visual-fail lost visual root cause in combined message")

            # --- (d): modules without ui/all -> fail immediately, visual not executed ---
            # Use the REAL should_run_hap_visual_gate (captured before mocking) with a
            # non-visual module (runtime) so the test exercises the actual predicate,
            # not a stubbed False. runtime is a valid HAP module that the real
            # predicate must classify as "no visual gate", proving run_hap_gate still
            # fails immediately and never launches the visual runner for such modules.
            _FakeOhosHypiumDevice.received_report_dir = None
            _host_call_indices.clear()

            class _HypiumFailNoVisualArgs:
                report_dir = Path(_hap_report_dir)
                skip_hap_build = True
                mode = "run"
                modules = "runtime"
                renderer_backend = "fusion-renderer"
                hap_build_mode = "debug"
                core_renderer_backend = "both"
                tier = "custom"
                golden_dir = ROOT_DIR / "compose/integration-tests/ohos-test-goldens"
                update_goldens = False
                visual_suite = "Compose"
                visual_case_filter = ""
                quarantine_file = ""
                ignore_quarantine = False
                golden_channel_tolerance = ""
                golden_max_diff_pixels = ""
                golden_max_diff_percent = ""
                gradle_arg = []
                report_recorder = None
                hap_bundle_name = _hap_bundle
                hap_artifacts = _hap_artifacts

            _prev_should_run_mock = _hap_gate_for_mock.should_run_hap_visual_gate
            _hap_gate_for_mock.should_run_hap_visual_gate = _orig_should_run
            try:
                # First prove the real predicate itself classifies the modules.
                if _orig_should_run("runtime") is not False:
                    raise GateError(
                        "self-test: real should_run_hap_visual_gate(runtime) did not return False"
                    )
                if _orig_should_run("ui") is not True:
                    raise GateError(
                        "self-test: real should_run_hap_visual_gate(ui) did not return True"
                    )
                _hap_gate_for_mock.run_hap_gate(_fake_hap_serial, _HypiumFailNoVisualArgs())
                raise GateError("self-test: hypium-fail/no-visual did not fail immediately")
            except ReportedGateError as error:
                cases = error.partial_cases
                names = [c.name for c in cases]
                status_by_name = {c.name: c.normalized_status() for c in cases}
                # The original Hypium failure is re-raised verbatim: same partial_cases
                # (snapshot PASS, state FAIL, summary FAIL) and no visual cases.
                hypium_expected = (
                    "hypium.snapshot.read_observer_sees_reads",
                    "hypium.state.mutableStateOf_update_value",
                    "hypium.summary",
                )
                if names != list(hypium_expected):
                    raise GateError(
                        f"self-test: hypium-fail/no-visual partial_cases drift: {names}"
                    )
                if status_by_name["hypium.snapshot.read_observer_sees_reads"] != "PASS":
                    raise GateError("self-test: hypium-fail/no-visual lost Hypium PASS")
                if status_by_name["hypium.state.mutableStateOf_update_value"] != "FAIL":
                    raise GateError("self-test: hypium-fail/no-visual lost Hypium FAIL")
                if status_by_name["hypium.summary"] != "FAIL":
                    raise GateError("self-test: hypium-fail/no-visual lost hypium.summary FAIL")
                # Visual runner must NOT have executed at all.
                if _host_call_indices != []:
                    raise GateError(
                        f"self-test: hypium-fail/no-visual executed visual runner: {_host_call_indices}"
                    )
                if any(n.startswith("visual.") for n in names):
                    raise GateError("self-test: hypium-fail/no-visual produced visual cases")
                _assert_no_leak(cases, error, "hypium-fail/no-visual")
            finally:
                _hap_gate_for_mock.should_run_hap_visual_gate = _prev_should_run_mock

            # Restore the passing Hypium output + clear host runner so the finally
            # block's restoration is not confused by leftover state.
            _FakeDevice.run_hypium_test = _orig_fake_run_hypium
    finally:
        _hap_gate_for_mock._load_current_hap_artifacts = _orig_load
        _hap_gate_for_mock.OhosHypiumDevice = _orig_ohos_device
        _hap_gate_for_mock.install_hap = _orig_install
        _hap_gate_for_mock.parse_visual_catalog_index = _orig_parse_catalog
        _hap_gate_for_mock._read_text = _orig_read_text
        _hap_gate_for_mock.should_run_hap_visual_gate = _orig_should_run
        _hap_gate_for_mock.read_quarantine_ids = _orig_read_q
        _hap_gate_for_mock.run_host_driven_rendering_visual_test = _orig_run_host
        _hap_gate_for_mock.resolve_visual_golden_policy = _orig_hap_golden

    # ---- _resolve_trash_command: macOS must use fixed /usr/bin/trash, no PATH lookup ----
    _trash_cmd = _resolve_trash_command()
    if sys.platform == "darwin":
        if _trash_cmd != ["/usr/bin/trash"]:
            raise GateError(
                f"self-test: macOS trash command must be [/usr/bin/trash], got {_trash_cmd!r}"
            )
        # No double-dash arguments — /usr/bin/trash takes bare paths, not --trash or flags.
        if any(arg.startswith("--") for arg in _trash_cmd):
            raise GateError("self-test: macOS trash command has unexpected -- arguments")
        if not Path("/usr/bin/trash").is_file():
            raise GateError("self-test: /usr/bin/trash does not exist on this macOS host")

    log("self-test passed")
