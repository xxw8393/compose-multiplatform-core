#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""OHOS Compose test gate CLI entry point and top-level orchestrator.

Delegates gate logic to focused modules:
  - ohos_test_common:   shared infrastructure (GateError, log/run, constants, device helpers)
  - ohos_test_modules:  module whitelist, tier, quarantine, four-source consistency
  - ohos_visual_gate:   visual marker parsing, host-driven visual, golden assertion
  - ohos_visual_goldens: shared/backend-specific golden placement policy
  - ohos_hap_gate:      HAP build/install/Hypium run
  - ohos_kn_gate:       KN build/run/probe
  - ohos_self_test:     consolidated self-test
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
import time
from pathlib import Path

from ohos_hap_gate import build_hap_gate, run_hap_gate
from ohos_kn_gate import build_kn_gate, run_kn_gate
from ohos_kn_tiers import (
    KN_CI_PROFILES,
    KN_TIER_CHOICES,
    kn_modules_for_tier,
    parse_kn_modules,
    validate_kn_ci_profile,
)
from ohos_self_test import run_self_test
from ohos_test_report import OhosTestCaseResult, OhosTestReportRecorder
from ohos_test_common import (
    DEFAULT_GRADLE_ARGS,
    KN_BUILD_GATE,
    RENDERER_BACKENDS,
    ROOT_DIR,
    TIER_CHOICES,
    GateError,
    log,
    redact_sensitive_text,
    resolve_device,
)
from ohos_test_modules import apply_tier, parse_hap_test_modules


def parse_args(argv: list[str]):
    parser = argparse.ArgumentParser(
        description="Runs the OHOS Compose KN build gate and HAP/Hypium runtime gate."
    )
    parser.add_argument(
        "--gate",
        choices=["kn", "hap", "all"],
        default="all",
        help="Gate selector: kn, hap, or all.",
    )
    parser.add_argument("--mode", choices=["build", "run"], default="build")
    parser.add_argument("--device", default=os.environ.get("HDC_TARGET", ""))
    parser.add_argument("--modules", default="all")
    parser.add_argument("--renderer-backend", choices=RENDERER_BACKENDS, default="fusion-renderer")
    parser.add_argument(
        "--hap-build-mode",
        choices=["debug", "release"],
        default="debug",
        help="HAP build mode used for backend-isolated artifact selection and verification.",
    )
    kn_selection = parser.add_mutually_exclusive_group()
    kn_selection.add_argument(
        "--kn-modules",
        default=None,
        help="Explicit developer-only Kotlin/Native module list.",
    )
    kn_selection.add_argument(
        "--kn-tier",
        choices=KN_TIER_CHOICES,
        default="legacy",
        help="Kotlin/Native tier. Independent from the HAP --tier switch.",
    )
    parser.add_argument(
        "--kn-ci-profile",
        choices=KN_CI_PROFILES,
        default="developer",
        help=(
            "Formal KN contract: presubmit requires smoke; protected/release "
            "require smoke plus --mode run --run-kn-native; "
            "UI/animation/input full coverage uses the independent HAP --tier full gate."
        ),
    )
    parser.add_argument("--skip-hap-build", action="store_true")
    parser.add_argument("--run-kn-native", action="store_true")
    parser.add_argument(
        "--golden-dir",
        type=Path,
        help=(
            "Golden root: screen-size subdirectories are selected from the actual "
            "screenshot size; root PNGs are shared by fusion-renderer/skia; "
            "renderer subdirectory PNGs are backend-specific."
        ),
    )
    parser.add_argument("--update-goldens", action="store_true")
    parser.add_argument("--golden-channel-tolerance", default="")
    parser.add_argument("--golden-max-diff-pixels", default="")
    parser.add_argument("--golden-max-diff-percent", default="")
    parser.add_argument("--gradle-arg", action="append", default=[])
    parser.add_argument(
        "--visual-suite",
        default="",
        help="Run only visual cases whose suite equals this value (e.g. Compose, ArkUIView).",
    )
    parser.add_argument(
        "--visual-case-filter",
        default="",
        help="Run only visual cases whose id contains this substring.",
    )
    parser.add_argument(
        "--quarantine-file",
        default="",
        help=(
            "Markdown file listing visual cases to skip as "
            "`- `case.id` reason: <reason>; owner: <owner>; remove when: <condition>`."
        ),
    )
    parser.add_argument(
        "--report-dir",
        type=Path,
        help="Write structured OHOS test reports under this directory.",
    )
    parser.add_argument(
        "--tier",
        choices=TIER_CHOICES,
        default="custom",
        help="CI tier preset: smoke (small), expanded (all + quarantine honored), "
        "full (all + quarantine ignored), custom (use --modules/--visual-suite as-is).",
    )
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args(argv)
    if args.golden_dir is None:
        args.golden_dir = ROOT_DIR / "compose/integration-tests/ohos-test-goldens"
    try:
        if args.kn_modules is None:
            args.kn_modules = kn_modules_for_tier(args.kn_tier)
        else:
            args.kn_modules = parse_kn_modules(args.kn_modules)
            # An explicit list cannot claim one of the reviewed formal tiers.
            args.kn_tier = "custom"
    except ValueError as error:
        raise GateError(str(error)) from error
    # Tier presets override --modules / --visual-suite; apply before validating modules.
    args.ignore_quarantine = False
    args.quarantine_ids = set()
    args.quarantine_entries = {}
    apply_tier(args)
    parse_hap_test_modules(args.modules)
    args.core_renderer_backend = os.environ.get(
        "COMPOSE_OHOS_CORE_RENDERER_BACKEND",
        "both",
    ).strip().lower()
    if args.core_renderer_backend not in {"both", "fusion-renderer", "skia"}:
        raise GateError(
            "Invalid COMPOSE_OHOS_CORE_RENDERER_BACKEND: "
            f"{args.core_renderer_backend}"
        )
    args.gradle_arg = [*DEFAULT_GRADLE_ARGS, *args.gradle_arg]
    try:
        validate_kn_ci_profile(
            gate=args.gate,
            profile=args.kn_ci_profile,
            tier=args.kn_tier,
            mode=args.mode,
            run_kn_native=args.run_kn_native,
        )
    except ValueError as error:
        raise GateError(str(error)) from error
    return args


def _failure_message(error: BaseException) -> str:
    if isinstance(error, subprocess.CalledProcessError):
        # run_streaming stores the redacted tail in ``output``; run(capture=True)
        # stores stdout in ``stdout``. Prefer whichever carries root-cause context so
        # the report names the real Gradle/tool failure, not just the command.
        detail = error.output or error.stdout or ""
        if detail:
            return str(error) + "\n" + detail
    return str(error)


def _add_skip_case(
    recorder: OhosTestReportRecorder,
    name: str,
    gate: str,
    args,
    device: str,
    message: str,
) -> None:
    recorder.add_case(
        OhosTestCaseResult(
            name=name,
            status="SKIP",
            duration_sec=0.0,
            gate=gate,
            mode=args.mode,
            modules=",".join(args.kn_modules) if gate == "kn" else args.modules,
            renderer_backend=args.renderer_backend,
            device=device,
            failure_message=message,
            execution_state=_execution_state_for(gate, name, "SKIP"),
        )
    )


def _execution_state_for(gate: str, name: str, status: str) -> str:
    """Return the KN executionState contract value for a case.

    kn_build PASS -> "linked-not-executed" (test.kexe linked, not yet run on device)
    kn_run PASS   -> "executed"            (test.kexe executed on device)
    any KN FAIL/SKIP -> "incomplete"        (link or execution did not complete)
    non-KN         -> "not-applicable"
    """
    if gate != "kn":
        return "not-applicable"
    upper = status.upper()
    if upper == "PASS":
        return "executed" if name == "kn_run" else "linked-not-executed"
    return "incomplete"


def _run_reported_case(
    recorder: OhosTestReportRecorder,
    name: str,
    gate: str,
    args,
    device: str,
    action,
) -> None:
    start = time.monotonic()
    try:
        extra_cases = action()
    except Exception as error:
        for case in getattr(error, "partial_cases", []):
            if isinstance(case, OhosTestCaseResult):
                recorder.add_case(case)
        recorder.add_case(
            OhosTestCaseResult(
                name=name,
                status="FAIL",
                duration_sec=time.monotonic() - start,
                gate=gate,
                mode=args.mode,
                modules=",".join(args.kn_modules) if gate == "kn" else args.modules,
                renderer_backend=args.renderer_backend,
                device=device,
                failure_message=_failure_message(error),
                execution_state=_execution_state_for(gate, name, "FAIL"),
            )
        )
        raise
    recorder.add_case(
        OhosTestCaseResult(
            name=name,
            status="PASS",
            duration_sec=time.monotonic() - start,
            gate=gate,
            mode=args.mode,
            modules=",".join(args.kn_modules) if gate == "kn" else args.modules,
            renderer_backend=args.renderer_backend,
            device=device,
            execution_state=_execution_state_for(gate, name, "PASS"),
        )
    )
    for case in extra_cases or []:
        if isinstance(case, OhosTestCaseResult):
            recorder.add_case(case)


def main(argv: list[str]) -> int:
    try:
        args = parse_args(argv)
    except GateError as error:
        print(
            "ERROR: " + redact_sensitive_text(str(error), ""),
            file=sys.stderr,
        )
        return 1
    recorder = OhosTestReportRecorder(args.report_dir)
    args.report_recorder = recorder
    exit_code = 0
    serial = ""
    try:
        if args.self_test:
            _run_reported_case(recorder, "self_test", "self-test", args, "", run_self_test)
        else:
            log(f"Compose OHOS test gate started: gate={args.gate} mode={args.mode} modules={args.modules}")
            if args.mode == "run":
                serial = resolve_device(args.device)
                log("Using OHOS device: <DEVICE>")

            if args.gate in {"kn", "all"}:
                _run_reported_case(recorder, "kn_build", "kn", args, serial, lambda: build_kn_gate(args))
                if args.mode == "run" and args.run_kn_native:
                    _run_reported_case(
                        recorder,
                        "kn_run",
                        "kn",
                        args,
                        serial,
                        lambda: run_kn_gate(serial, args),
                    )
                elif args.mode == "run":
                    skip_message = (
                        f"{KN_BUILD_GATE}: device execution skipped. test.kexe direct execution is "
                        "device-policy dependent; pass --run-kn-native to force it."
                    )
                    log(skip_message)
                    _add_skip_case(recorder, "kn_run", "kn", args, serial, skip_message)

            if args.gate in {"hap", "all"}:
                _run_reported_case(recorder, "hap_build", "hap", args, serial, lambda: build_hap_gate(args))
                if args.mode == "run":
                    _run_reported_case(
                        recorder,
                        "hap_run",
                        "hap",
                        args,
                        serial,
                        lambda: run_hap_gate(serial, args),
                    )

            log("Compose OHOS test gate completed")
    except Exception as error:
        if not any(case.normalized_status() == "FAIL" for case in recorder.cases):
            recorder.add_case(
                OhosTestCaseResult(
                    name="orchestration",
                    status="FAIL",
                    duration_sec=0.0,
                    gate="orchestration",
                    mode=args.mode,
                    modules=args.modules,
                    renderer_backend=args.renderer_backend,
                    device=serial,
                    failure_message=_failure_message(error),
                )
            )
        print(
            "ERROR: " + redact_sensitive_text(_failure_message(error), serial),
            file=sys.stderr,
        )
        exit_code = 1
    finally:
        if args.report_dir is not None:
            try:
                recorder.write()
                log(
                    "Compose OHOS test report written: "
                    + redact_sensitive_text(str(args.report_dir), serial)
                )
            except Exception as error:
                print(
                    "ERROR: failed to write OHOS test report: "
                    + redact_sensitive_text(str(error), serial),
                    file=sys.stderr,
                )
                exit_code = 1
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
