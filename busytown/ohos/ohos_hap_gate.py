#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""HAP gate: build, install, Hypium run, and visual gate orchestration."""

from __future__ import annotations

import re
import tempfile
import time
from pathlib import Path
from typing import Dict, List, Optional, Tuple

from ohos_hypium_device import HypiumUnavailableError, OhosHypiumDevice
from ohos_test_report import OhosTestCaseResult
from ohos_hap_artifacts import (
    HapArtifact,
    archive_hap_provenance_for_report,
    load_build_report_reference,
    load_hap_artifact_manifest,
    record_build_report_reference,
)
from ohos_test_common import (
    HAP_DIR,
    HAP_RUNTIME_GATE,
    RENDERING_VISUAL_TEST_CATALOG_KT,
    ROOT_DIR,
    GateError,
    ReportedGateError,
    _read_text,
    install_hap,
    log,
    redact_sensitive_text,
    run_streaming,
)
from ohos_test_modules import (
    parse_hap_test_modules,
    parse_visual_catalog_index,
    read_quarantine_ids,
    should_run_hap_visual_gate,
    should_skip_visual_case,
)
from ohos_visual_gate import run_host_driven_rendering_visual_test
from ohos_visual_goldens import golden_id_for_case_id, resolve_visual_golden_policy


def _report_subdir(args, name: str) -> Optional[Path]:
    report_dir = getattr(args, "report_dir", None)
    if report_dir is None:
        return None
    path = report_dir / name
    path.mkdir(parents=True, exist_ok=True)
    return path


def _archives_haps_in_current_report(args) -> bool:
    """A fresh build owns HAP archives; a skip-build run references prior archives."""
    return args.mode == "build" or not args.skip_hap_build


def _load_current_hap_artifacts(
    args,
    record_report: bool = True,
) -> tuple[str, list[HapArtifact]]:
    bundle_name, artifacts = load_hap_artifact_manifest(
        HAP_DIR,
        args.renderer_backend,
        args.modules,
        args.hap_build_mode,
        args.core_renderer_backend,
    )
    if args.mode == "run":
        unsigned_roles = [
            artifact.role
            for artifact in artifacts
            if artifact.signing_status != "signed"
        ]
        if unsigned_roles:
            raise GateError(
                "HAP run requires signed backend-isolated artifacts; unsigned roles: "
                + ", ".join(unsigned_roles)
            )
    args.hap_bundle_name = bundle_name
    args.hap_artifacts = artifacts
    if not record_report:
        return bundle_name, artifacts
    recorder = getattr(args, "report_recorder", None)
    if recorder is not None and recorder.report_dir is not None:
        archive_haps = _archives_haps_in_current_report(args)
        build_report_reference = (
            None
            if archive_haps
            else load_build_report_reference(
                HAP_DIR,
                args.renderer_backend,
                ROOT_DIR,
                artifacts,
            )
        )
        if (
            not archive_haps
            and build_report_reference.get("status") != "available"
        ):
            raise GateError(
                "Skip-build HAP run requires an available, verified build report "
                "provenance reference"
            )
        report_artifacts, provenance = archive_hap_provenance_for_report(
            recorder.report_dir,
            args.renderer_backend,
            bundle_name,
            artifacts,
            args.modules,
            args.hap_build_mode,
            args.core_renderer_backend,
            args.tier,
            archive_haps,
            build_report_reference,
        )
        for artifact in report_artifacts:
            recorder.add_artifact(artifact)
        recorder.set_provenance(provenance)
        if archive_haps:
            record_build_report_reference(
                HAP_DIR,
                args.renderer_backend,
                recorder.report_dir,
                ROOT_DIR,
                artifacts,
            )
    return bundle_name, artifacts


def build_hap_gate(args) -> None:
    parse_hap_test_modules(args.modules)
    log(
        f"{HAP_RUNTIME_GATE}: building OHOS instrumented test launcher/HAP "
        f"modules={args.modules} rendererBackend={args.renderer_backend}"
    )
    if args.skip_hap_build:
        log(f"{HAP_RUNTIME_GATE}: skipping HAP build and reusing existing artifacts")
        _load_current_hap_artifacts(args)
        return
    run_streaming(
        [
            str(HAP_DIR / "build_test_hap.sh"),
            "--modules",
            args.modules,
            "--renderer-backend",
            args.renderer_backend,
            "--" + args.hap_build_mode,
        ]
        + [
            item
            for gradle_arg in (args.gradle_arg or [])
            for item in ("--gradle-arg", gradle_arg)
        ]
    )
    _load_current_hap_artifacts(args)


def _visual_case_result(
    case_id: str,
    status: str,
    duration_sec: float,
    serial: str,
    args,
    failure_message: str = "",
) -> OhosTestCaseResult:
    return OhosTestCaseResult(
        name=f"visual.{case_id}",
        status=status,
        duration_sec=duration_sec,
        gate="hap.visual",
        mode=args.mode,
        modules=args.modules,
        renderer_backend=args.renderer_backend,
        device=serial,
        failure_message=failure_message,
    )


def _hypium_case_result(
    case_id: str,
    status: str,
    serial: str,
    args,
    failure_message: str = "",
) -> OhosTestCaseResult:
    return OhosTestCaseResult(
        name=f"hypium.{case_id}",
        status=status,
        duration_sec=0.0,
        gate="hap.hypium",
        mode=args.mode,
        modules=args.modules,
        renderer_backend=args.renderer_backend,
        device=serial,
        failure_message=failure_message,
    )


def parse_hypium_case_results(output_text: str, serial: str, args) -> List[OhosTestCaseResult]:
    results: List[OhosTestCaseResult] = []
    current_test = ""
    seen = set()
    for raw_line in output_text.splitlines():
        line = raw_line.strip()
        if line.startswith("OHOS_REPORT_STATUS: test="):
            current_test = line.split("=", 1)[1].strip()
            continue
        if not line.startswith("OHOS_REPORT_STATUS_CODE:"):
            continue
        if not current_test:
            continue
        status_code = line.split(":", 1)[1].strip()
        if status_code == "1":
            continue
        if current_test in seen:
            continue
        seen.add(current_test)
        if status_code == "0":
            results.append(_hypium_case_result(current_test, "PASS", serial, args))
        else:
            results.append(
                _hypium_case_result(
                    current_test,
                    "FAIL",
                    serial,
                    args,
                    f"Hypium status code {status_code}",
                )
            )
    return results


def _hypium_failure_context(output_text: str, max_lines: int = 80) -> str:
    relevant = [
        line.strip()
        for line in output_text.splitlines()
        if (
            re.search(
                r"Tests run:|Failure:|Error:|Pass:|Ignore:|Ignored:|Skip:|Skipped:|TestFinished-ResultCode:",
                line,
            )
            or (
                "OHOS_REPORT_STATUS: stream=" in line
                and not line.rstrip().endswith("stream=")
            )
        )
    ]
    if not relevant:
        relevant = [line.strip() for line in output_text.splitlines()[-max_lines:]]
    return "\n".join(relevant[-max_lines:]).strip()


def _parse_hypium_summary(output_text: str) -> dict[str, list[int]]:
    """Collect every explicit Hypium summary field value (no last-wins).

    Required fields: Tests run/Failure/Error/Pass. Optional: Ignore/Ignored and
    Skip/Skipped (each synonym pair bucketed together). Each field maps to the
    list of all explicit int values seen, in order; an empty list means the
    field was absent. Repeated identical values are kept as repeats; the caller
    (_validate_hypium_summary) decides whether repeats agree or conflict, so a
    ``Failure:1`` later overwritten by ``Failure:0`` surfaces as a conflict
    rather than being silently masked by last-wins.
    """
    summary: dict[str, list[int]] = {
        "tests_run": [],
        "failure": [],
        "error": [],
        "pass": [],
        "ignore": [],
        "skip": [],
    }
    # Collect ALL explicit matches per field per line (finditer), so a single
    # line like `Failure:1 ... Failure:0` yields both values and surfaces as a
    # conflict rather than only the first match. Ignore/Ignored and
    # Skip/Skipped are bucketed together (synonym pairs).
    for line in output_text.splitlines():
        for m in re.finditer(r"\bTests run:\s*(\d+)", line):
            summary["tests_run"].append(int(m.group(1)))
        for m in re.finditer(r"\bFailure:\s*(\d+)", line):
            summary["failure"].append(int(m.group(1)))
        for m in re.finditer(r"\bError:\s*(\d+)", line):
            summary["error"].append(int(m.group(1)))
        for m in re.finditer(r"\bPass:\s*(\d+)", line):
            summary["pass"].append(int(m.group(1)))
        for m in re.finditer(r"\b(?:Ignore|Ignored):\s*(\d+)", line):
            summary["ignore"].append(int(m.group(1)))
        for m in re.finditer(r"\b(?:Skip|Skipped):\s*(\d+)", line):
            summary["skip"].append(int(m.group(1)))
    return summary


def _hypium_summary_field(
    values: list[int], label: str, problems: list[str], *, required: bool
) -> Optional[int]:
    """Return the effective value for a summary field, surfacing conflicts.

    Repeated identical values are accepted (the last is used for arithmetic).
    Distinct values are a conflict, appended to *problems* as a clear root-cause
    (the last value is still returned so the rest of the contract can report
    concrete mismatches). A missing required field is itself a problem; a missing
    optional field returns None (treated as 0 by arithmetic) with no problem.
    """
    if not values:
        if required:
            problems.append(f"summary field {label} missing")
        return None
    distinct = set(values)
    if len(distinct) > 1:
        problems.append(f"summary field {label} conflicting values: {values}")
    return values[-1]


def _validate_hypium_summary(
    output_text: str,
    hypium_case_results: list[OhosTestCaseResult],
    serial: str,
    args,
) -> None:
    """Dynamic Hypium summary contract.

    Required: all four summary fields (Tests run/Failure/Error/Pass) present and
    self-consistent with parsed case results. Each field collects ALL explicit
    values; repeated identical values are accepted, but DISTINCT values are a
    conflict (no last-wins masking). Optional Ignore/Ignored and Skip/Skipped
    synonym pairs are bucketed together; they default to 0 when missing but must
    be 0 when present (ignored/skipped cases are never counted as PASS).
    TestFinished-ResultCode must be present as well-formed whole-line
    ``TestFinished-ResultCode: <int>`` entries, every value 0; a prefix present
    but malformed, non-zero, or conflicting values all fail.

    Any violation fails via ReportedGateError, preserving parsed cases PLUS a
    unique ``hypium.summary`` FAIL (appended once even if business FAILs exist)
    so the contract root-cause is never hidden by an outer hap_run FAIL. The
    summary FAIL's ``failure_message`` and the outer ReportedGateError share one
    redacted, head+tail-bounded root-cause (<= ``_HYPIUM_SUMMARY_BUDGET`` chars,
    with an explicit ``<truncated>`` marker); raw serial/home/report paths never
    reach ``partial_cases``.
    """
    summary = _parse_hypium_summary(output_text)
    parsed_count = len(hypium_case_results)
    parsed_pass = sum(1 for c in hypium_case_results if c.normalized_status() == "PASS")
    parsed_fail = sum(1 for c in hypium_case_results if c.normalized_status() == "FAIL")
    failure_context = _hypium_failure_context(output_text)

    problems: list[str] = []
    # Collect all explicit values per field; repeated identical values are OK,
    # conflicting values are a problem (no last-wins masking). Ignore/Skip are
    # optional; a missing optional field counts as 0 for arithmetic.
    tests_run = _hypium_summary_field(summary["tests_run"], "Tests run", problems, required=True)
    failure_n = _hypium_summary_field(summary["failure"], "Failure", problems, required=True)
    error_n = _hypium_summary_field(summary["error"], "Error", problems, required=True)
    pass_n = _hypium_summary_field(summary["pass"], "Pass", problems, required=True)
    ignore_n = _hypium_summary_field(summary["ignore"], "Ignore", problems, required=False) or 0
    skip_n = _hypium_summary_field(summary["skip"], "Skip", problems, required=False) or 0

    if tests_run is not None and tests_run <= 0:
        problems.append(f"Tests run={tests_run} (parsed={parsed_count}); zero/negative is not a pass")
    if tests_run is not None and tests_run > 0 and parsed_count != tests_run:
        problems.append(f"parsed case count={parsed_count} != Tests run={tests_run}")
    if pass_n is not None and parsed_pass != pass_n:
        problems.append(f"parsed PASS={parsed_pass} != summary Pass={pass_n}")
    if failure_n is not None and error_n is not None:
        sum_failure_error = failure_n + error_n
        if parsed_fail != sum_failure_error:
            problems.append(
                f"parsed FAIL={parsed_fail} != summary Failure+Error={sum_failure_error} "
                f"(Failure={failure_n} Error={error_n})"
            )
    # Total arithmetic: Tests run == Pass + Failure + Error + Ignore + Skip
    # (optional missing fields count as 0).
    if all(v is not None for v in (tests_run, pass_n, failure_n, error_n)):
        total = pass_n + failure_n + error_n + ignore_n + skip_n
        if tests_run != total:
            problems.append(
                f"total mismatch: Tests run={tests_run} != "
                f"Pass({pass_n})+Failure({failure_n})+Error({error_n})"
                f"+Ignore({ignore_n})+Skip({skip_n})={total}"
            )
    # Ignored/skipped cases must never masquerade as PASS.
    if ignore_n > 0:
        problems.append(f"summary Ignore={ignore_n}; ignored cases cannot count as PASS")
    if skip_n > 0:
        problems.append(f"summary Skip={skip_n}; skipped cases cannot count as PASS")
    if failure_n is not None and failure_n > 0:
        problems.append(f"summary Failure={failure_n}")
    if error_n is not None and error_n > 0:
        problems.append(f"summary Error={error_n}")

    # TestFinished-ResultCode: whole-line, well-formed, all values 0, at least one.
    rc_problems = _validate_hypium_result_code(output_text)
    problems.extend(rc_problems)

    if not problems:
        return

    detail = "; ".join(problems)
    # Build the full root-cause + context, redact the WHOLE thing once, then
    # head+tail bound the redacted text to the Hypium budget so the root-cause
    # head AND context tail both survive in a strictly bounded message. The
    # outer ReportedGateError and the summary FAIL case share this one string;
    # raw serial/home/report paths never reach partial_cases.
    root_cause = f"{HAP_RUNTIME_GATE} Hypium summary contract failed: {detail}."
    if failure_context:
        root_cause = f"{root_cause}\n{failure_context}"
    summary_root = redact_sensitive_text(root_cause, serial)
    summary_root = _hypium_bound_head_tail(summary_root, _HYPIUM_SUMMARY_BUDGET)
    summary_fail = _hypium_case_result("summary", "FAIL", serial, args, summary_root)
    hypium_case_results.append(summary_fail)
    raise ReportedGateError(summary_root, hypium_case_results)


_HYPIUM_SUMMARY_BUDGET = 4000


def _hypium_bound_head_tail(text: str, budget: int) -> str:
    """Bound ``text`` to at most ``max(budget, 0)`` chars, keeping head + tail.

    Head preserves the root-cause prefix; tail preserves recent context. The
    middle is replaced by an explicit ``... <truncated N chars> ...`` marker so
    the elision is visible and the total length stays within budget. Empty text
    and budget <= 0 yield the empty string (never a placeholder that would
    itself violate the bound). Local to the Hypium summary path; the KN gate's
    private bounder is deliberately not imported to avoid cross-module coupling.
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
        return text[:budget]
    head_n = avail // 2
    tail_n = avail - head_n
    dropped = len(text) - (head_n + tail_n)
    marker = f"... <truncated {dropped} chars> ..."
    avail = budget - len(marker)
    if avail <= 0:
        marker = "... <truncated> ..."
        avail = budget - len(marker)
    head_n = avail // 2
    tail_n = avail - head_n
    return text[:head_n] + marker + text[-tail_n:]


def _validate_hypium_result_code(output_text: str) -> list[str]:
    """Validate every TestFinished-ResultCode line; return a list of problem strings.

    Each line carrying the ``TestFinished-ResultCode:`` prefix must be a
    well-formed whole-line ``TestFinished-ResultCode: <int>`` whose value is 0.
    A missing line, a malformed prefix line, a non-zero value, or conflicting
    values across multiple lines each surface a distinct, clear problem.
    """
    problems: list[str] = []
    rc_re = re.compile(r"^\s*TestFinished-ResultCode:\s*(-?\d+)\s*$")
    values: list[int] = []
    malformed: list[str] = []
    for line in output_text.splitlines():
        if "TestFinished-ResultCode:" not in line:
            continue
        match = rc_re.match(line)
        if not match:
            malformed.append(line.strip())
            continue
        values.append(int(match.group(1)))
    if malformed:
        problems.append(
            "TestFinished-ResultCode malformed line(s): "
            + " | ".join(malformed)
        )
    if not values:
        problems.append("TestFinished-ResultCode missing")
    else:
        distinct = set(values)
        if len(distinct) > 1:
            problems.append(
                f"TestFinished-ResultCode conflicting values: {values}"
            )
        for v in values:
            if v != 0:
                problems.append(f"TestFinished-ResultCode non-zero: {v}")
                break
    return problems


def select_visual_case_indexes(
    visual_catalog: List[Tuple[str, str]],
    args,
) -> Tuple[List[int], Dict[str, str]]:
    runnable_indexes: List[int] = []
    skip_reasons: Dict[str, str] = {}
    for index, (case_id, suite) in enumerate(visual_catalog):
        if should_skip_visual_case(case_id, suite, args):
            skip_reasons[case_id] = "visual case skipped by suite/filter/quarantine"
            continue
        golden_policy = resolve_visual_golden_policy(
            args.golden_dir,
            golden_id_for_case_id(case_id),
            args.renderer_backend,
            args.update_goldens,
        )
        if not golden_policy.applies_to_current_backend:
            required_backends = ",".join(golden_policy.required_renderer_backends)
            skip_reasons[case_id] = (
                f"backend-specific golden requires renderer backend(s) {required_backends}; "
                f"current backend is {args.renderer_backend}"
            )
            continue
        runnable_indexes.append(index)
    return runnable_indexes, skip_reasons


def _combined_hypium_visual_root_cause(
    hypium_failure: ReportedGateError,
    visual_message: str,
    serial: str,
    *,
    visual_also_failed: bool,
) -> str:
    """Build the human-facing root cause when Hypium failed and visual evidence was collected.

    The Hypium summary contract already failed before the visual/golden gate ran.
    Visual evidence collection continued (the visual gate either raised too, or it
    passed) so the final report carries BOTH layers' per-case results; the overall
    gate stays FAIL because Hypium failed. This helper never swallows the Hypium
    failure and never converts it to SKIP/PASS: it always prefixes the Hypium
    root cause. The returned string is redacted so raw serial/home/report paths
    never reach ``partial_cases`` or the console. ``visual_message`` is the
    already-collected visual root cause (or an empty string when the visual gate
    passed); it is appended verbatim after the Hypium root cause.
    """
    hypium_root = hypium_failure.args[0] if hypium_failure.args else str(hypium_failure)
    visual_note = (
        "visual evidence collection continued and the visual gate also failed"
        if visual_also_failed
        else "visual evidence collection continued and the visual gate passed"
    )
    combined = (
        f"{HAP_RUNTIME_GATE} Hypium summary contract already failed; "
        f"{visual_note}; the overall gate remains failed. "
        f"Hypium root cause: {hypium_root}"
    )
    if visual_message:
        combined = f"{combined}\nVisual root cause: {visual_message}"
    return redact_sensitive_text(combined, serial)


def _emit_visual_gate_error(
    message: str,
    partial_cases: List[OhosTestCaseResult],
    hypium_failure: "ReportedGateError | None",
    serial: str,
    *,
    cause: "Optional[BaseException]" = None,
) -> None:
    """Raise a visual-gate ReportedGateError, layering Hypium context when present.

    When the Hypium summary contract already failed, the visual gate still ran so
    both layers' evidence is preserved (the caller-built ``partial_cases`` already
    contain Hypium PASS/FAIL/summary plus the visual PASS/SKIP/FAIL results).
    This helper only augments the human-facing root cause: it prefixes the Hypium
    failure and states the overall gate remains failed. It never swallows the
    Hypium failure and never converts it to SKIP/PASS. When Hypium passed, the
    message and partial_cases are emitted unchanged (behavior identical to a
    direct ``raise ReportedGateError``).
    """
    if hypium_failure is not None:
        message = _combined_hypium_visual_root_cause(
            hypium_failure, message, serial, visual_also_failed=True,
        )
    if cause is not None:
        raise ReportedGateError(message, partial_cases) from cause
    raise ReportedGateError(message, partial_cases)


def run_hap_gate(serial: str, args) -> List[OhosTestCaseResult]:
    bundle_name, artifacts = _load_current_hap_artifacts(args, record_report=False)
    artifacts_by_role = {artifact.role: artifact for artifact in artifacts}
    main_hap = artifacts_by_role["main"].path
    test_hap = artifacts_by_role["test"].path

    # Resolve the Hypium report subdir BEFORE connect so the device uses the
    # harness-controlled dir (not a hidden mkdtemp); None keeps the no-report-dir
    # fallback (connect defaults to mkdtemp).
    hypium_dir = _report_subdir(args, "hypium")
    try:
        device_context = OhosHypiumDevice.connect(serial, hypium_dir)
    except HypiumUnavailableError as error:
        raise GateError(str(error)) from error

    with device_context as device:
        log(f"{HAP_RUNTIME_GATE}: installing HAPs on device <DEVICE>")
        install_hap(device, main_hap)
        install_hap(device, test_hap)

        log(f"{HAP_RUNTIME_GATE}: waking device before Hypium launch")
        device.wake_and_unlock()
        # The screen must stay awake for the whole device session: Hypium tests
        # run up to 180s and the visual/golden gate then screenshots the display
        # per case. A single wake_and_unlock only wakes once; without a heartbeat
        # the OHOS screen-off timeout blanks the display mid-run and snapshot_display
        # captures a black screen, failing the pixel-perfect golden gate spuriously.
        log(f"{HAP_RUNTIME_GATE}: starting keep-screen-on heartbeat for the device session")
        device.keep_screen_on()

        log(f"{HAP_RUNTIME_GATE}: running Hypium tests")
        output_file = (
            hypium_dir / "hypium-output.log"
            if hypium_dir is not None
            else Path(tempfile.mkstemp(prefix="compose-ohos-hap.")[1])
        )
        output_text = device.run_hypium_test(
            bundle_name,
            "entry_test",
            "OpenHarmonyTestRunner",
        )
        safe_output_text = redact_sensitive_text(output_text, serial)
        print(
            safe_output_text,
            end="" if safe_output_text.endswith("\n") else "\n",
            flush=True,
        )
        output_file.write_text(safe_output_text, errors="replace")
        hypium_case_results = parse_hypium_case_results(output_text, serial, args)

        # Hypium summary contract: capture failure without blocking visual
        # evidence collection. If modules include visual (ui/all), the visual/
        # golden gate still runs so the final report has both layers' evidence.
        # The overall result remains FAIL when Hypium fails.
        hypium_failure: ReportedGateError | None = None
        try:
            _validate_hypium_summary(output_text, hypium_case_results, serial, args)
        except ReportedGateError as error:
            hypium_failure = error
            log(
                f"{HAP_RUNTIME_GATE}: Hypium summary contract failed; "
                "visual evidence collection will continue; overall gate remains failed"
            )

        if not should_run_hap_visual_gate(args.modules):
            log(f"{HAP_RUNTIME_GATE}: HAP visual/golden gate skipped for modules={args.modules}")
            if hypium_failure is not None:
                raise hypium_failure
            log(f"{HAP_RUNTIME_GATE} passed")
            return hypium_case_results

        log(f"{HAP_RUNTIME_GATE}: running HAP visual/golden gate")
        visual_dir = _report_subdir(args, "visual")
        if visual_dir is not None:
            hilog_file = visual_dir / "hilog.log"
            screenshot_dir = visual_dir / "screenshots"
            screenshot_dir.mkdir(parents=True, exist_ok=True)
        else:
            hilog_file = Path(tempfile.mkstemp(prefix="compose-ohos-hap-visual.")[1])
            screenshot_dir = Path(tempfile.mkdtemp(prefix="compose-ohos-hap-screenshots."))

        # Mirror the Kotlin catalog order so suite/filter/quarantine can hard-skip cases by
        # index *before* launching the ability. catalogTotal stays authoritative: the first
        # launched case's reported catalogTotal must equal the parsed count, otherwise the
        # existing "catalog changed" check raises.
        visual_catalog = parse_visual_catalog_index(_read_text(RENDERING_VISUAL_TEST_CATALOG_KT))
        expected_total = len(visual_catalog)
        quarantine_ids = (
            set() if args.ignore_quarantine else read_quarantine_ids(args.quarantine_file or "")
        )
        args.quarantine_ids = quarantine_ids
        runnable_indexes, skip_reasons = select_visual_case_indexes(visual_catalog, args)
        if skip_reasons:
            log(
                f"{HAP_RUNTIME_GATE}: skipping {len(skip_reasons)} visual case(s) "
                f"(suite={args.visual_suite or '*'} filter={args.visual_case_filter or '*'} "
                f"quarantine={len(quarantine_ids)} ignored={args.ignore_quarantine}): "
                f"{', '.join(skip_reasons)}"
            )

        # Pre-compute SKIP results for every skipped case so they are never lost, even if
        # a later case fails or the catalog mismatches. These are appended to the final
        # result list unconditionally.
        precomputed_skip_results: List[OhosTestCaseResult] = [
            _visual_case_result(
                case_id, "SKIP", 0.0, serial, args, skip_reasons[case_id],
            )
            for case_id, _suite in visual_catalog
            if case_id in skip_reasons
        ]

        # Zero-execution is a formal gate failure: a visual gate that runs no cases
        # cannot pass. This covers expected_total==0 (empty catalog) and
        # runnable_indexes==[] (all filtered/quarantined/backend-skipped).
        if expected_total == 0 or not runnable_indexes:
            selection_fail = _visual_case_result(
                "selection",
                "FAIL",
                0.0,
                serial,
                args,
                (
                    f"{HAP_RUNTIME_GATE} visual gate selected 0 runnable cases "
                    f"(catalogTotal={expected_total} runnable={len(runnable_indexes)}); "
                    "a visual gate that executes no cases cannot pass"
                ),
            )
            _emit_visual_gate_error(
                selection_fail.failure_message,
                [*hypium_case_results, *precomputed_skip_results, selection_fail],
                hypium_failure,
                serial,
            )

        checked_cases: List[str] = []
        visual_case_results: List[OhosTestCaseResult] = []
        catalog_total: Optional[int] = None
        runnable_set = set(runnable_indexes)
        index = 0
        while index < expected_total:
            if index not in runnable_set:
                index += 1
                continue
            case_start = time.monotonic()
            try:
                result = run_host_driven_rendering_visual_test(
                    device, index, args, screenshot_dir, hilog_file,
                )
            except Exception as error:
                # Capture the failure for this case, then re-raise with ALL results
                # so Hypium PASSes, prior visual PASSes, pre-computed SKIPs, and this
                # FAIL are preserved in the report. The original cause is retained
                # and redacted so the report stays actionable without leaking serial/path.
                case_id_for_fail = visual_catalog[index][0] if index < expected_total else f"index-{index}"
                visual_fail = _visual_case_result(
                    case_id_for_fail,
                    "FAIL",
                    time.monotonic() - case_start,
                    serial,
                    args,
                    redact_sensitive_text(str(error), serial),
                )
                _emit_visual_gate_error(
                    redact_sensitive_text(
                        f"{HAP_RUNTIME_GATE} visual gate failed at index={index} "
                        f"id={case_id_for_fail}: {error}",
                        serial,
                    ),
                    [
                        *hypium_case_results,
                        *visual_case_results,
                        *precomputed_skip_results,
                        visual_fail,
                    ],
                    hypium_failure,
                    serial,
                    cause=error,
                )
            # Validate case_id BEFORE appending PASS: the device must have returned
            # the exact case id the catalog declared for this index. A mismatch means
            # catalog/dispatch drift; the current case is FAIL-only, prior PASSes kept.
            expected_case_id = visual_catalog[index][0]
            if result.case_id != expected_case_id:
                case_id_mismatch_fail = _visual_case_result(
                    expected_case_id,
                    "FAIL",
                    time.monotonic() - case_start,
                    serial,
                    args,
                    (
                        f"{HAP_RUNTIME_GATE} rendering visual test case id mismatch at index={index}: "
                        f"expected={expected_case_id} actual={result.case_id}; "
                        "catalog/dispatch drift detected"
                    ),
                )
                _emit_visual_gate_error(
                    redact_sensitive_text(case_id_mismatch_fail.failure_message, serial),
                    [
                        *hypium_case_results,
                        *visual_case_results,
                        *precomputed_skip_results,
                        case_id_mismatch_fail,
                    ],
                    hypium_failure,
                    serial,
                )
            # Validate catalogTotal BEFORE appending PASS: a mismatch means the
            # current case cannot be trusted as a PASS, so it is FAIL-only.
            if catalog_total is None:
                catalog_total = result.catalog_total
                if catalog_total != expected_total:
                    mismatch_fail = _visual_case_result(
                        expected_case_id,
                        "FAIL",
                        time.monotonic() - case_start,
                        serial,
                        args,
                        (
                            f"{HAP_RUNTIME_GATE} rendering visual test catalog total mismatch: "
                            f"parsed={expected_total} device={catalog_total}. "
                            "Update parse_visual_catalog_index or RenderingVisualTestCatalog.kt."
                        ),
                    )
                    _emit_visual_gate_error(
                        mismatch_fail.failure_message,
                        [*hypium_case_results, *visual_case_results, *precomputed_skip_results, mismatch_fail],
                        hypium_failure,
                        serial,
                    )
                log(f"{HAP_RUNTIME_GATE}: rendering visual test catalog discovered total={catalog_total}")
            elif catalog_total != result.catalog_total:
                mismatch_fail = _visual_case_result(
                    expected_case_id,
                    "FAIL",
                    time.monotonic() - case_start,
                    serial,
                    args,
                    (
                        f"{HAP_RUNTIME_GATE} rendering visual test catalog changed: "
                        f"expected={catalog_total} actual={result.catalog_total}"
                    ),
                )
                _emit_visual_gate_error(
                    mismatch_fail.failure_message,
                    [*hypium_case_results, *visual_case_results, *precomputed_skip_results, mismatch_fail],
                    hypium_failure,
                    serial,
                )
            # All validations passed: now it is safe to record this case as PASS.
            visual_case_results.append(
                _visual_case_result(
                    result.case_id,
                    "PASS",
                    time.monotonic() - case_start,
                    serial,
                    args,
                )
            )
            checked_cases.append(result.case_id)
            index += 1

        skipped_count = expected_total - len(checked_cases)
        log(
            f"{HAP_RUNTIME_GATE} HAP visual gate passed: "
            f"VISUAL_CASES_DONE total={catalog_total} passed={len(checked_cases)} "
            f"skipped={skipped_count} failed=0 hostDriven=true"
        )
        log(
            f"{HAP_RUNTIME_GATE} screenshot golden gate passed: "
            f"checked={len(checked_cases)} skipped={skipped_count} artifacts={screenshot_dir}"
        )
        # Hypium already failed: the visual gate passed, but the overall gate stays
        # FAIL. Raise a combined ReportedGateError so partial_cases carry BOTH the
        # Hypium PASS/FAIL/summary results and the visual PASS/SKIP results. Case
        # names stay disjoint (hypium.* vs visual.*); the Hypium failure is never
        # swallowed or converted to SKIP/PASS.
        if hypium_failure is not None:
            raise ReportedGateError(
                _combined_hypium_visual_root_cause(
                    hypium_failure, "", serial, visual_also_failed=False,
                ),
                [*hypium_case_results, *visual_case_results, *precomputed_skip_results],
            )
        log(f"{HAP_RUNTIME_GATE} passed")
        return [*hypium_case_results, *visual_case_results, *precomputed_skip_results]
