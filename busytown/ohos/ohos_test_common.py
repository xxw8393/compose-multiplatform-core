#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""Shared infrastructure: constants, GateError, log/run/stream, device helpers."""

from __future__ import annotations

import re
import subprocess
from collections import deque
from datetime import datetime
from pathlib import Path
from typing import Iterable, Optional

from ohos_hypium_device import OhosHypiumDevice


SCRIPT_DIR = Path(__file__).resolve().parent
ROOT_DIR = SCRIPT_DIR.parent.parent
HAP_DIR = ROOT_DIR / "compose/integration-tests/ohos-test-hap"
REMOTE_BASE = "/data/local/tmp/compose_ohos_tests"
DEFAULT_KN_MODULES = [
    "collection/collection",
    "compose/runtime/runtime",
    "compose/runtime/runtime-retain",
    "compose/ui/ui-geometry",
    "compose/ui/ui-unit",
    "compose/ui/ui-util",
    "graphics/graphics-shapes",
]
DEFAULT_GRADLE_ARGS = [
    "--no-daemon",
    "-Dorg.gradle.jvmargs=-Xmx4g",
    "-Pkotlin.native.cacheKind.ohosArm64=none",
]
RENDERER_BACKENDS = ["fusion-renderer", "skia"]
RENDERER_BACKEND_IDS = {
    "skia": 0,
    "fusion-renderer": 1,
}
LAUNCHER_DIR = ROOT_DIR / "compose/integration-tests/ohos-test-launcher"
BUILD_TEST_HAP_SH = HAP_DIR / "build_test_hap.sh"
LAUNCHER_BUILD_GRADLE = LAUNCHER_DIR / "build.gradle"
OHOS_TEST_MODULE_CATALOG_KT = (
    LAUNCHER_DIR
    / "src/ohosArm64Main/kotlin/androidx/compose/ui/test/launcher/OhosTestModuleCatalog.kt"
)
RENDERING_VISUAL_TEST_CATALOG_KT = (
    LAUNCHER_DIR
    / "src/ohosArm64Main/kotlin/androidx/compose/ui/test/launcher/RenderingVisualTestCatalog.kt"
)
UI_FOUNDATION_TEST_ENTRY_KT = (
    ROOT_DIR
    / "compose/ui/ui/src/ohosInstrumentedTest/kotlin/androidx/compose/ui/test/InAppTestEntryPoint.kt"
)
DEFAULT_QUARANTINE_MD = LAUNCHER_DIR / "OHOS_TEST_QUARANTINE.md"
TEST_INTEROPS_ETS = (
    HAP_DIR
    / "entry/src/main/ets/pages/TestInterops.ets"
)
VISUAL_GOLDEN_DIR = ROOT_DIR / "compose/integration-tests/ohos-test-goldens"
TIER_CHOICES = ["custom", "smoke", "expanded", "full"]
HAP_VISUAL_CASE_TIMEOUT_SECONDS = 75
TEST_APP_BUNDLE = "org.jetbrains.compose.testapp"
TEST_APP_MODULE = "entry"
TEST_APP_ABILITY = "EntryAbility"
RENDERING_VISUAL_TEST_INDEX_PARAMETER = "composeRenderingVisualTestIndex"
RENDERING_VISUAL_TEST_RUN_ID_PARAMETER = "composeRenderingVisualTestRunId"
KN_BUILD_GATE = "KN build gate"
HAP_RUNTIME_GATE = "HAP/Hypium runtime gate"
_HOME_DIR = Path.home()


class GateError(RuntimeError):
    pass


class ReportedGateError(GateError):
    """A gate failure that preserves case-level results collected before the failure."""

    def __init__(self, message: str, partial_cases: Iterable[object] = ()):
        super().__init__(message)
        self.partial_cases = list(partial_cases)


def redact_sensitive_text(value: str, device: str = "") -> str:
    """Redact workspace/home paths and the selected device from persisted/console text."""
    redacted = value
    replacements = [
        (str(ROOT_DIR), "<WORKSPACE>"),
        (str(_HOME_DIR), "<HOME>"),
    ]
    if len(device) >= 4:
        replacements.append((device, "<DEVICE>"))
    for source, replacement in sorted(
        replacements,
        key=lambda item: len(item[0]),
        reverse=True,
    ):
        if source:
            redacted = redacted.replace(source, replacement)
    return redacted


def log(message: str) -> None:
    print(f"[{datetime.now().strftime('%Y-%m-%d %H:%M:%S')}] {message}", flush=True)


def run(
    command: list[str],
    *,
    cwd: Optional[Path] = None,
    capture: bool = False,
    check: bool = True,
) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        command,
        cwd=str(cwd) if cwd else None,
        text=True,
        errors="replace",
        stdout=subprocess.PIPE if capture else None,
        stderr=subprocess.STDOUT if capture else None,
        check=check,
    )


def stream(command: list[str], *, cwd: Optional[Path] = None) -> int:
    process = subprocess.Popen(
        command,
        cwd=str(cwd) if cwd else None,
        text=True,
        errors="replace",
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
    )
    assert process.stdout is not None
    for line in process.stdout:
        print(redact_sensitive_text(line), end="", flush=True)
    return process.wait()


def run_streaming(
    command: list[str],
    *,
    cwd: Optional[Path] = None,
    failure_tail_lines: int = 200,
) -> subprocess.CompletedProcess[str]:
    """Stream command output while retaining enough tail context for failure reports."""
    process = subprocess.Popen(
        command,
        cwd=str(cwd) if cwd else None,
        text=True,
        errors="replace",
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
    )
    assert process.stdout is not None
    output_tail = deque(maxlen=failure_tail_lines)
    for line in process.stdout:
        safe_line = redact_sensitive_text(line)
        print(safe_line, end="", flush=True)
        output_tail.append(safe_line)
    return_code = process.wait()
    tail_text = "".join(output_tail)
    completed = subprocess.CompletedProcess(command, return_code, stdout=tail_text)
    if return_code != 0:
        raise subprocess.CalledProcessError(return_code, command, output=tail_text)
    return completed


def hdc_command(serial: str, *args: str, capture: bool = False, check: bool = True):
    command = ["hdc"]
    if serial:
        command.extend(["-t", serial])
    command.extend(args)
    try:
        result = run(command, capture=True, check=check)
    except subprocess.CalledProcessError as error:
        output = redact_sensitive_text(error.stdout or "", serial).strip()
        message = f"hdc command failed on <DEVICE>: exit={error.returncode}"
        if output:
            message += f"\n{output}"
        raise GateError(message) from error
    if result.stdout and not capture:
        safe_output = redact_sensitive_text(result.stdout, serial)
        print(
            safe_output,
            end="" if safe_output.endswith("\n") else "\n",
            flush=True,
        )
    return result


def install_hap(device: OhosHypiumDevice, hap: Path) -> None:
    try:
        output = device.install_app(hap, "-r")
    except Exception as error:
        raise GateError(
            redact_sensitive_text(f"HAP install failed: {hap}: {error}", device.serial)
        ) from error
    if output:
        safe_output = redact_sensitive_text(output, device.serial)
        print(
            safe_output,
            end="" if safe_output.endswith("\n") else "\n",
            flush=True,
        )
    if re.search(r"failed to install bundle|install failed|error:", output, re.IGNORECASE):
        raise GateError(f"HAP install failed: {hap}")


def module_to_gradle_path(module: str) -> str:
    return ":" + module.replace("/", ":")

def module_to_out_path(module: str) -> Path:
    text = (ROOT_DIR / "settings.gradle").read_text(encoding="utf-8")
    m = re.search(r"""rootProject\.name\s*=\s*['"]([^'"]+)['"]""", text)
    name = m.group(1) if m else ROOT_DIR.name
    return ROOT_DIR / "out" / name / module / "build/bin/ohosArm64/debugTest/test.kexe"

def resolve_device(device: str) -> str:
    if device:
        return device
    result = run(["hdc", "list", "targets"], capture=True)
    targets = [
        line.split()[0]
        for line in result.stdout.splitlines()
        if line.strip() and not line.split()[0].startswith("Empty")
    ]
    if not targets:
        raise GateError("No OHOS device found. Connect a device or use --mode build.")
    if len(targets) != 1:
        raise GateError(
            f"Multiple OHOS devices found (count={len(targets)}). "
            "Pass --device <serial>; target identifiers are intentionally not printed."
        )
    return targets[0]


def resolve_signed_hap(signed_hap: Path, unsigned_hap: Path) -> Path:
    if signed_hap.is_file():
        return signed_hap
    if unsigned_hap.is_file():
        raise GateError(
            f"Signed HAP not found: {signed_hap}. Found unsigned HAP instead: {unsigned_hap}. "
            "Inject local/CI signing config before --mode run; signing material must not be committed."
        )
    raise GateError(f"Signed HAP not found: {signed_hap}")


def _read_text(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")
