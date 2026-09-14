#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""Visual gate: marker parsing, host-driven visual case runner, golden sample assertion, input injection."""

from __future__ import annotations

import re
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Optional

from ohos_hypium_device import OhosHypiumDevice
from ohos_test_common import (
    HAP_RUNTIME_GATE,
    HAP_VISUAL_CASE_TIMEOUT_SECONDS,
    RENDERER_BACKEND_IDS,
    RENDERING_VISUAL_TEST_INDEX_PARAMETER,
    RENDERING_VISUAL_TEST_RUN_ID_PARAMETER,
    SCRIPT_DIR,
    TEST_APP_ABILITY,
    TEST_APP_BUNDLE,
    TEST_APP_MODULE,
    GateError,
    log,
    redact_sensitive_text,
    run,
)
from ohos_visual_goldens import resolve_visual_golden_policy


@dataclass(frozen=True)
class RenderingVisualTestRunResult:
    case_id: str
    catalog_total: int


def check_visual_case_gate_log(log_text: str, expected_total: Optional[int] = None) -> bool:
    if re.search(r"VISUAL_CASE_FAIL|FAIL: visual\.", log_text):
        return False
    matches = re.findall(
        r"VISUAL_CASES_DONE total=(\d+) passed=(\d+) failed=(\d+)",
        log_text,
    )
    if not matches:
        return False
    total, passed, failed = (int(value) for value in matches[-1])
    if failed != 0 or total != passed:
        return False
    return expected_total is None or total == expected_total


def visual_case_done_total(log_text: str) -> Optional[int]:
    matches = re.findall(r"VISUAL_CASES_DONE total=(\d+) passed=\d+ failed=0", log_text)
    if not matches:
        return None
    return int(matches[-1])


def visual_case_catalog_total(log_text: str) -> Optional[int]:
    matches = re.findall(r"VISUAL_CASES_CATALOG total=(\d+)", log_text)
    if matches:
        return int(matches[-1])
    matches = re.findall(r"VISUAL_CASES_START total=1 catalogTotal=(\d+) hostDriven=true", log_text)
    if matches:
        return int(matches[-1])
    matches = re.findall(r"VISUAL_CASE_DONE id=\S+ index=\d+ passed=\d+ failed=\d+ catalogTotal=(\d+)", log_text)
    if matches:
        return int(matches[-1])
    return None


def visual_case_done_passed(log_text: str, index: int, case_id: str) -> bool:
    escaped_id = re.escape(case_id)
    return bool(
        re.search(
            rf"VISUAL_CASE_DONE id={escaped_id} index={index} passed=1 failed=0 catalogTotal=\d+",
            log_text,
        )
    )


def marker_value(line: str, key: str) -> str:
    for token in line.split():
        if token.startswith(f"{key}="):
            return token.split("=", 1)[1]
    return ""


def check_render_backend_gate_log(log_text: str, expected_backend: str) -> bool:
    if "RENDER_BACKEND_FAIL" in log_text:
        return False
    matches = re.findall(r"RENDER_BACKEND id=(-?\d+) name=([A-Za-z0-9_-]+)", log_text)
    if not matches:
        return False
    backend_id, backend_name = matches[-1]
    return int(backend_id) == RENDERER_BACKEND_IDS[expected_backend] and backend_name == expected_backend


def read_visual_gate_hilog(device: OhosHypiumDevice, pid: str) -> str:
    """Read this run's hilog by PID only; no global clear, no grep/tail pipe.

    Callers must slice the returned text with ``visual_run_log_slice`` (using the
    current runId) before treating any marker as a result, so PID reuse or stale
    logs cannot fake a pass. The raw text must never be persisted or printed
    verbatim; use ``persist_visual_hilog_snapshot`` to redact before writing.
    """
    return device.read_hilog_for_pid(pid, tail_lines=4000)


def persist_visual_hilog_snapshot(raw_text: str, hilog_file: Path, serial: str) -> str:
    """Redact raw hilog then persist only the redacted text to hilog_file.

    The raw text (which may carry serial, home, or workspace paths) never
    touches disk; only the redacted snapshot is written and returned, so callers
    can safely use the returned text for printing/reporting. Pass either the raw
    PID hilog or a per-run slice — both are redacted the same way.
    """
    redacted = redact_sensitive_text(raw_text, serial)
    hilog_file.write_text(redacted, errors="replace")
    return redacted


def archive_existing_visual_hilog(hilog_file: Path) -> Optional[Path]:
    """Move an existing hilog_file aside so the next run starts from a clean path.

    If hilog_file already exists (a previous visual case reused this path), the
    file is renamed into a sibling ``obsolete/`` directory under a unique
    time-ns-suffixed name so its stale content can never be mistaken for the
    current run's slice — e.g. a timeout before this run's START line would
    otherwise read the prior case's redacted log as if it were current. Never
    deletes or truncates. Returns the moved path, or None when there was
    nothing to move (no-op).
    """
    if not hilog_file.exists() and not hilog_file.is_symlink():
        return None
    obsolete_dir = hilog_file.parent / "obsolete"
    obsolete_dir.mkdir(parents=True, exist_ok=True)
    ts = time.time_ns()
    candidate = obsolete_dir / f"{hilog_file.stem}-{ts}{hilog_file.suffix}"
    counter = 1
    # Safe increment if a candidate already exists or is a (possibly broken)
    # symlink; never overwrite an archived file.
    while candidate.exists() or candidate.is_symlink():
        candidate = obsolete_dir / f"{hilog_file.stem}-{ts}-{counter}{hilog_file.suffix}"
        counter += 1
    hilog_file.rename(candidate)
    log(f"{HAP_RUNTIME_GATE}: staleHilogMoved to obsolete/{candidate.name}")
    return candidate


def visual_run_log_slice(log_text: str, run_id: str) -> str:
    """Return the slice of log_text belonging to the run with the exact runId.

    A run is delimited by a ``VISUAL_CASES_START`` line whose whole ``runId=``
    token equals *run_id* exactly. The slice spans from that START line up to
    (but excluding) the next ``VISUAL_CASES_START`` line. Logs before the
    matching START (older same-PID output) and logs at/after the next START (a
    later run) are excluded.

    Returns the empty string when *run_id* is empty, when no START line carries
    the exact runId, or when the runId appears only on non-START lines (so a
    stray or merely similar runId cannot fabricate a slice).
    """
    if not run_id:
        return ""
    lines = log_text.splitlines()
    start_idx = None
    for i, line in enumerate(lines):
        if "VISUAL_CASES_START" in line and marker_value(line, "runId") == run_id:
            start_idx = i
            break
    if start_idx is None:
        return ""
    slice_lines: list[str] = []
    for j in range(start_idx, len(lines)):
        line = lines[j]
        if j > start_idx and "VISUAL_CASES_START" in line:
            break
        slice_lines.append(line)
    return "\n".join(slice_lines)


def run_id_marker_seen(log_text: str, run_id: str) -> bool:
    """Return True iff a VISUAL_CASES_START line carries the exact runId.

    Only a whole ``runId=<run_id>`` token on a ``VISUAL_CASES_START`` line marks
    the current run; a runId token elsewhere, or a merely similar runId, does
    not. This delegates to ``visual_run_log_slice`` so callers and the poll loop
    share one isolation boundary.
    """
    return bool(visual_run_log_slice(log_text, run_id))


def _missing_markers_context(log_text: str) -> str:
    """Join only the device-side 'Missing visual markers' lines.

    These lines carry the device's verdict that a marker is genuinely missing
    (e.g. ``Missing visual markers for compose.x: rendering.visual_case.compose.x.compose_visual_content_composed``).
    A marker name appearing elsewhere in the log (a normal successful emission on
    a PASS, or a stale line from another run) must NOT count as missing, so the
    hint is scoped to these lines only. Returns '' when no such line exists.
    """
    return "\n".join(
        line for line in log_text.splitlines()
        if "Missing visual markers" in line
    )


def visual_failure_hint(log_text: str) -> str:
    hints: list[str] = []
    # Scope the "marker is missing" hints to the device-side 'Missing visual
    # markers' lines only, so a normally emitted marker on a PASSING case (whose
    # name still appears in the log) does not produce a false 'missing' hint.
    missing_context = _missing_markers_context(log_text)
    if "compose_visual_content_composed" in missing_context:
        hints.append(
            "Compose visual content marker is missing; check RenderingVisualTestCatalog.kt composeContent and RealRenderingTestContent.kt."
        )
    if "arkts_" in missing_context or "arkUIView" in missing_context:
        hints.append(
            "ArkUIView marker is missing; check RenderingVisualTestCatalog.kt interopName/requiresInput and TestInterops.ets builder/probe."
        )
    if "VISUAL_GOLDEN_SAMPLE_FAIL" in log_text:
        hints.append("Golden sample bounds failed; check TestPage.ets ROI/probe layout and the rendering visual test viewport.")
    if "Missing visual markers" in log_text:
        hints.append(
            "Visual marker polling timed out; inspect the listed marker names and the corresponding Kotlin/ArkTS case implementation."
        )
    if not hints:
        return ""
    unique_hints = list(dict.fromkeys(hints))
    return "\nHint: " + " ".join(unique_hints)


def assert_visual_golden_sample(device: OhosHypiumDevice, sample_line: str, output_dir: Path, args) -> str:
    values = {
        key: marker_value(sample_line, key)
        for key in [
            "id",
            "golden",
            "x",
            "y",
            "width",
            "height",
            "channelTolerance",
            "maxDiffPixels",
            "maxDiffPercent",
        ]
    }
    for key in ["id", "golden", "x", "y", "width", "height"]:
        if not values[key]:
            raise GateError(f"Malformed VISUAL_GOLDEN_SAMPLE missing {key}: {sample_line}")
    channel_tolerance = args.golden_channel_tolerance or values["channelTolerance"] or "0"
    max_diff_pixels = args.golden_max_diff_pixels or values["maxDiffPixels"] or "0"
    max_diff_percent = args.golden_max_diff_percent or values["maxDiffPercent"] or "0"
    golden_policy = resolve_visual_golden_policy(
        args.golden_dir,
        values["golden"],
        args.renderer_backend,
        args.update_goldens,
    )
    if golden_policy.selected_path is None:
        raise GateError(
            f"Visual golden {values['golden']} is scoped to "
            f"{','.join(golden_policy.required_renderer_backends)}, not {args.renderer_backend}"
        )

    safe_id = re.sub(r"[^A-Za-z0-9_.-]", "_", values["id"])
    remote_image = f"/data/local/tmp/compose_visual_golden_{safe_id}.png"
    local_image = output_dir / f"{safe_id}_screen.png"

    device.capture_lossless_png(remote_image, local_image)

    command = [
        str(SCRIPT_DIR / "ohos_screenshot_assert.py"),
        "--actual",
        str(local_image),
        "--golden-dir",
        str(getattr(golden_policy, "selected_dir", None) or golden_policy.selected_path.parent),
        "--golden-id",
        values["golden"],
        "--output-dir",
        str(output_dir),
        "--x",
        values["x"],
        "--y",
        values["y"],
        "--width",
        values["width"],
        "--height",
        values["height"],
        "--channel-tolerance",
        channel_tolerance,
        "--max-diff-pixels",
        max_diff_pixels,
        "--max-diff-percent",
        max_diff_percent,
    ]
    if args.update_goldens:
        command.append("--update-goldens")
    result = run(command, capture=True, check=False)
    if result.returncode != 0:
        raise GateError(((result.stdout or "") + (result.stderr or "")).strip())
    required_backends = ",".join(golden_policy.required_renderer_backends)
    return (
        f"goldenScope={golden_policy.scope} requiredBackends={required_backends} "
        f"{result.stdout.strip()}"
    )


def inject_visual_input(device: OhosHypiumDevice, sample_line: str) -> None:
    x = int(marker_value(sample_line, "x"))
    y = int(marker_value(sample_line, "y"))
    width = int(marker_value(sample_line, "width"))
    height = int(marker_value(sample_line, "height"))
    center_x = x + width // 2
    center_y = y + height // 2
    device.touch(center_x, center_y)


def run_host_driven_rendering_visual_test(
    device: OhosHypiumDevice,
    index: int,
    args,
    screenshot_dir: Path,
    hilog_file: Path,
) -> RenderingVisualTestRunResult:
    # Archive any hilog left by a previous case that reused this path, so a
    # timeout before this run's START line cannot read stale content as if it
    # were the current run's. Never deletes; renames to obsolete/<unique>.log.
    archive_existing_visual_hilog(hilog_file)
    run_id = f"{args.renderer_backend}-{index}-{time.time_ns()}"
    device.force_stop_app(TEST_APP_BUNDLE)
    device.start_ability(
        TEST_APP_BUNDLE,
        TEST_APP_MODULE,
        TEST_APP_ABILITY,
        parameters={
            RENDERING_VISUAL_TEST_INDEX_PARAMETER: index,
            RENDERING_VISUAL_TEST_RUN_ID_PARAMETER: run_id,
        },
    )
    # Resolve the current app PID (short retry) and read only this run's hilog.
    # No global hilog clear; PID + runId isolate the result.
    app_pid = device.pidof(TEST_APP_BUNDLE)

    input_sent: set[str] = set()
    golden_checked: set[str] = set()
    backend_checked = False
    catalog_total: Optional[int] = None
    case_id = ""
    run_id_seen = False
    deadline = time.time() + HAP_VISUAL_CASE_TIMEOUT_SECONDS

    while time.time() < deadline:
        time.sleep(1)
        # Raw PID hilog stays in memory ONLY for slicing. It is never parsed,
        # printed, or persisted verbatim; only the redacted current-run slice is
        # trusted and written to disk.
        raw_hilog = read_visual_gate_hilog(device, app_pid)
        current_slice = visual_run_log_slice(raw_hilog, run_id)
        if not current_slice:
            # No START line for this runId yet (or only stale/other-run logs):
            # keep waiting. Do not parse or persist raw output.
            continue
        # Persist + print only the redacted current-run slice.
        safe_hilog = persist_visual_hilog_snapshot(current_slice, hilog_file, device.serial)
        if not run_id_seen:
            run_id_seen = True
            log(f"{HAP_RUNTIME_GATE}: runId={run_id} confirmed for caseIndex={index}")
        catalog_total = visual_case_catalog_total(current_slice) or catalog_total

        if "RENDER_BACKEND_FAIL" in current_slice:
            print(safe_hilog, file=sys.stderr)
            raise GateError(f"{HAP_RUNTIME_GATE} render backend query failed for rendering visual test {index}. See {hilog_file}")

        if not backend_checked and check_render_backend_gate_log(current_slice, args.renderer_backend):
            log(f"{HAP_RUNTIME_GATE}: render backend verified rendererBackend={args.renderer_backend} caseIndex={index}")
            backend_checked = True

        if re.search(r"RENDER_BACKEND id=(-?\d+) name=([A-Za-z0-9_-]+)", current_slice) and not backend_checked:
            print(safe_hilog, file=sys.stderr)
            raise GateError(
                f"{HAP_RUNTIME_GATE} render backend mismatch for rendering visual test {index}: "
                f"expected={args.renderer_backend}. See {hilog_file}"
            )

        if re.search(
            r"VISUAL_CASE_FAIL|VISUAL_GOLDEN_SAMPLE_FAIL|FAIL: rendering(\.rendering)?\.arkUIView_|FAIL: visual\.",
            current_slice,
        ):
            print(safe_hilog, file=sys.stderr)
            raise GateError(
                f"{HAP_RUNTIME_GATE} HAP visual/golden gate failed for rendering visual test {index}. "
                f"See {hilog_file}{visual_failure_hint(current_slice)}"
            )

        for sample_line in re.findall(r".*VISUAL_GOLDEN_SAMPLE id=.*", current_slice):
            golden_id = marker_value(sample_line, "id")
            if not golden_id:
                raise GateError(f"Malformed VISUAL_GOLDEN_SAMPLE: {sample_line}")
            case_id = case_id or golden_id
            if marker_value(sample_line, "input") == "true" and golden_id not in input_sent:
                log(f"{HAP_RUNTIME_GATE}: injecting input for {golden_id}")
                inject_visual_input(device, sample_line)
                input_sent.add(golden_id)
                continue
            if marker_value(sample_line, "input") == "true":
                click_marker = f"rendering.visual_case.{golden_id}.arkts_click_event"
                if click_marker not in current_slice:
                    continue
            if golden_id not in golden_checked:
                log(f"{HAP_RUNTIME_GATE}: asserting screenshot golden for {golden_id}")
                try:
                    result = assert_visual_golden_sample(device, sample_line, screenshot_dir, args)
                except GateError as error:
                    raise GateError(
                        f"{error}\n{HAP_RUNTIME_GATE} screenshot golden assertion failed for {golden_id}. "
                        f"Artifacts: {screenshot_dir}"
                    ) from error
                log(f"VISUAL_GOLDEN_PASS id={golden_id} {result}")
                golden_checked.add(golden_id)

        if case_id and visual_case_done_passed(current_slice, index, case_id):
            if not backend_checked or case_id not in golden_checked:
                continue
            if catalog_total is None:
                raise GateError(f"{HAP_RUNTIME_GATE} rendering visual test {case_id} did not report catalog total")
            log(f"{HAP_RUNTIME_GATE}: rendering visual test passed index={index} id={case_id}")
            return RenderingVisualTestRunResult(case_id=case_id, catalog_total=catalog_total)

    # Timeout: report from the redacted, persisted hilog only (never raw). If the
    # runId was never confirmed, the slice/hilog_file may be empty/stale, which
    # itself is the diagnostic (the START line for this runId never appeared).
    final_hilog = hilog_file.read_text(errors="replace") if hilog_file.exists() else ""
    if final_hilog:
        print(final_hilog, file=sys.stderr)
    raise GateError(
        f"{HAP_RUNTIME_GATE} rendering visual test timed out index={index}. "
        f"See {hilog_file}{visual_failure_hint(final_hilog)}"
    )
