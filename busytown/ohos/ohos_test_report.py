#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""Structured report writer for OHOS Compose test gates."""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Iterable, List, Optional
from xml.etree import ElementTree as ET

from ohos_test_common import redact_sensitive_text


_VALID_STATUSES = {"PASS", "FAIL", "SKIP"}
# executionState contract consumed by CI (cicd-toolkit kn_report_modules).
#   "linked-not-executed" — KN build gate PASS (test.kexe linked, not yet run on device)
#   "executed"            — KN run gate PASS (test.kexe executed on device)
#   "incomplete"          — KN FAIL/SKIP (link or execution did not complete)
#   "not-applicable"      — non-KN cases (HAP/Hypium/visual/self-test); also the default.
_VALID_EXECUTION_STATES = frozenset(
    {"linked-not-executed", "executed", "incomplete", "not-applicable"}
)
_ANSI_ESCAPE = re.compile(r"\x1b\[[0-9;]*m")
# Provenance/JSON field names whose value identifies a device; redacted to <DEVICE>.
_DEVICE_FIELDS = frozenset(
    {"device", "deviceid", "deviceserial", "serial", "udid", "hdctarget"}
)
# Provenance/JSON field names whose value exposes signing material, credentials, or secrets.
_SENSITIVE_FIELDS = frozenset(
    {
        "signingconfigpath",
        "profilepath",
        "keypath",
        "keystorepath",
        "certificatepath",
        "password",
        "keypassword",
        "storepassword",
        "privatekey",
        "privatekeypassword",
        "apikey",
        "token",
        "secret",
    }
)


@dataclass
class OhosTestCaseResult:
    name: str
    status: str
    duration_sec: float
    gate: str
    mode: str
    modules: str
    renderer_backend: str
    device: str
    failure_message: str = ""
    log_file: str = ""
    # executionState: KN-specific execution phase contract consumed by CI
    # (cicd-toolkit kn_report_modules). Legal values are fixed in
    # _VALID_EXECUTION_STATES; the default is "not-applicable" (non-KN cases).
    # KN contract: kn_build PASS -> "linked-not-executed"; kn_run PASS ->
    # "executed"; any KN FAIL/SKIP -> "incomplete". schemaVersion stays 2.
    execution_state: str = "not-applicable"
    # Optional per-case Kotlin/Native execution counts. KN run-gate per-module
    # cases carry the parsed executed/failed totals when a Konan summary was
    # successfully parsed (PASS or FAIL); non-KN cases leave them None. When
    # None the field is omitted from every output (never fabricated as 0) so
    # consumers can distinguish "not measured" from "zero".
    executed_test_count: Optional[int] = None
    failed_test_count: Optional[int] = None

    def normalized_status(self) -> str:
        status = self.status.upper()
        if status not in _VALID_STATUSES:
            raise ValueError(f"Invalid OHOS test report status: {self.status}")
        return status

    def normalized_execution_state(self) -> str:
        state = self.execution_state
        if state not in _VALID_EXECUTION_STATES:
            raise ValueError(
                f"Invalid OHOS test report executionState: {self.execution_state!r}"
            )
        return state


@dataclass(frozen=True)
class OhosTestArtifact:
    name: str
    path: str
    sha256: str
    size_bytes: int


def _iso_now() -> str:
    return datetime.now().astimezone().isoformat(timespec="seconds")


def _safe_file_stem(value: str) -> str:
    stem = re.sub(r"[^A-Za-z0-9_.-]+", "_", value.strip())
    stem = stem.strip("._")
    return stem or "case"


def _redact_text(value: str, device: str = "") -> str:
    return redact_sensitive_text(value, device)


def _redacted_device(device: str) -> str:
    return "<DEVICE>" if device else ""


def _normalize_field_name(name: str) -> str:
    return str(name).lower().replace("_", "")


def _redact_json_value(value):
    if isinstance(value, str):
        return _redact_text(value)
    if isinstance(value, list):
        return [_redact_json_value(item) for item in value]
    if isinstance(value, tuple):
        return [_redact_json_value(item) for item in value]
    if isinstance(value, dict):
        redacted = {}
        for key, item in value.items():
            normalized = _normalize_field_name(key)
            if normalized in _DEVICE_FIELDS:
                redacted[str(key)] = "<DEVICE>"
            elif normalized in _SENSITIVE_FIELDS:
                redacted[str(key)] = "<REDACTED>"
            else:
                redacted[str(key)] = _redact_json_value(item)
        return redacted
    return value


def _artifact_to_json(artifact: OhosTestArtifact) -> dict:
    path = Path(artifact.path)
    if path.is_absolute() or ".." in path.parts:
        raise ValueError(f"OHOS report artifact path must be relative: {artifact.path}")
    if not re.fullmatch(r"[0-9a-f]{64}", artifact.sha256):
        raise ValueError(f"OHOS report artifact SHA-256 is invalid: {artifact.name}")
    return {
        "name": artifact.name,
        "path": path.as_posix(),
        "sha256": artifact.sha256,
        "sizeBytes": artifact.size_bytes,
    }


def _redacted_failure_message(case: OhosTestCaseResult) -> str:
    return _redact_text(case.failure_message, case.device)


def _write_case_logs(report_dir: Path, cases: List[OhosTestCaseResult]) -> None:
    logs_dir = report_dir / "logs"
    logs_dir.mkdir(parents=True, exist_ok=True)
    used_names = set()
    for index, case in enumerate(cases, start=1):
        stem = _safe_file_stem(case.name)
        file_name = f"{index:03d}-{stem}.log"
        while file_name in used_names:
            file_name = f"{index:03d}-{stem}-{len(used_names)}.log"
        used_names.add(file_name)
        case.log_file = f"logs/{file_name}"
        lines = [
            f"name={case.name}",
            f"status={case.normalized_status()}",
            f"duration_sec={case.duration_sec:.3f}",
            f"gate={case.gate}",
            f"mode={case.mode}",
            f"modules={case.modules}",
            f"rendererBackend={case.renderer_backend}",
            f"device={_redacted_device(case.device)}",
            f"executionState={case.normalized_execution_state()}",
        ]
        if case.executed_test_count is not None:
            lines.append(f"executedTestCount={case.executed_test_count}")
        if case.failed_test_count is not None:
            lines.append(f"failedTestCount={case.failed_test_count}")
        if case.failure_message:
            lines.append("failure_message=" + _redacted_failure_message(case))
        (logs_dir / file_name).write_text("\n".join(lines) + "\n", encoding="utf-8")


def _case_to_json(case: OhosTestCaseResult) -> dict:
    payload = {
        "name": case.name,
        "status": case.normalized_status(),
        "durationSec": round(case.duration_sec, 3),
        "gate": case.gate,
        "mode": case.mode,
        "modules": case.modules,
        "rendererBackend": case.renderer_backend,
        "device": _redacted_device(case.device),
        "failureMessage": _redacted_failure_message(case),
        "logFile": case.log_file,
        "executionState": case.normalized_execution_state(),
    }
    if case.executed_test_count is not None:
        payload["executedTestCount"] = case.executed_test_count
    if case.failed_test_count is not None:
        payload["failedTestCount"] = case.failed_test_count
    return payload


def _failed_cases(cases: Iterable[OhosTestCaseResult]) -> List[OhosTestCaseResult]:
    return [case for case in cases if case.normalized_status() == "FAIL"]


def _failure_excerpt(case: OhosTestCaseResult, max_chars: int = 600) -> str:
    lines = [
        _ANSI_ESCAPE.sub("", line).strip()
        for line in _redacted_failure_message(case).splitlines()
        if _ANSI_ESCAPE.sub("", line).strip()
    ]
    if not lines:
        return "No failure reason recorded. See the case log"
    root_cause_lines = [
        line
        for line in lines
        if re.search(
            r"error message:|\b[\w.]*?(?:exception|error)[\w.]*\b|not found|no exported member",
            line,
            re.IGNORECASE,
        )
    ]
    failure_lines = [
        line
        for line in lines
        if re.search(r"\bfail(?:ed|ure)?\b", line, re.IGNORECASE)
    ]
    selected: list[str] = []
    if root_cause_lines:
        selected.append(root_cause_lines[0])
    for line in failure_lines[-3:]:
        if line not in selected:
            selected.append(line)
    if not selected:
        selected = lines if len(lines) <= 4 else [lines[0], *lines[-3:]]
    excerpt = " | ".join(selected)
    if len(excerpt) > max_chars:
        excerpt = excerpt[: max_chars - 3] + "..."
    return excerpt


def _totals(cases: Iterable[OhosTestCaseResult]) -> dict:
    total = passed = failed = skipped = 0
    duration = 0.0
    for case in cases:
        total += 1
        duration += max(0.0, case.duration_sec)
        status = case.normalized_status()
        if status == "PASS":
            passed += 1
        elif status == "FAIL":
            failed += 1
        elif status == "SKIP":
            skipped += 1
    return {
        "total": total,
        "passed": passed,
        "failed": failed,
        "skipped": skipped,
        "durationSec": round(duration, 3),
    }


def _write_summary_json(
    report_dir: Path,
    generated_at: str,
    cases: List[OhosTestCaseResult],
    artifacts: List[OhosTestArtifact],
    provenance: dict,
) -> None:
    payload = {
        "schemaVersion": 2,
        "generatedAt": generated_at,
        "result": "FAIL" if any(case.normalized_status() == "FAIL" for case in cases) else "PASS",
        "totals": _totals(cases),
        "artifacts": [_artifact_to_json(artifact) for artifact in artifacts],
        "provenance": _redact_json_value(provenance),
        "cases": [_case_to_json(case) for case in cases],
    }
    (report_dir / "summary.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )


def _write_summary_text(
    report_dir: Path,
    generated_at: str,
    cases: List[OhosTestCaseResult],
    artifacts: List[OhosTestArtifact],
    provenance: dict,
) -> None:
    totals = _totals(cases)
    failures = _failed_cases(cases)
    lines = [
        "Compose OHOS test report",
        f"Generated at: {generated_at}",
        (
            "Result: "
            + ("FAIL" if totals["failed"] else "PASS")
            + f"  total={totals['total']} pass={totals['passed']} "
            + f"fail={totals['failed']} skip={totals['skipped']} "
            + f"duration={totals['durationSec']:.3f}s"
        ),
        "",
        "Failure location:",
    ]
    if failures:
        for index, case in enumerate(failures, start=1):
            failure_meta = (
                f"   gate={case.gate} mode={case.mode} modules={case.modules} "
                f"rendererBackend={case.renderer_backend} "
                f"device={_redacted_device(case.device) or '-'} "
                f"executionState={case.normalized_execution_state()}"
            )
            if case.executed_test_count is not None:
                failure_meta += f" executedTestCount={case.executed_test_count}"
            if case.failed_test_count is not None:
                failure_meta += f" failedTestCount={case.failed_test_count}"
            lines.extend(
                [
                    f"{index}. {case.name}",
                    failure_meta,
                    f"   Reason: {_failure_excerpt(case)}",
                    f"   Case log: {case.log_file}",
                ]
            )
        lines.extend(["", "Failure details: failures.txt"])
    else:
        lines.append("None")
    lines.extend(["", "Artifacts and sources:"])
    if artifacts:
        for artifact in artifacts:
            lines.append(
                f"- {artifact.name} path={artifact.path} sha256={artifact.sha256} "
                f"sizeBytes={artifact.size_bytes}"
            )
    else:
        lines.append("None")
    if provenance:
        safe_provenance = json.dumps(
            _redact_json_value(provenance),
            ensure_ascii=False,
            sort_keys=True,
        )
        lines.append(f"- provenance={safe_provenance}")
    lines.extend(["", "Cases:"])
    for case in cases:
        line = (
            f"- {case.normalized_status()} {case.name} "
            f"gate={case.gate} mode={case.mode} modules={case.modules} "
            f"rendererBackend={case.renderer_backend} "
            f"device={_redacted_device(case.device) or '-'} "
            f"executionState={case.normalized_execution_state()} "
            f"duration={case.duration_sec:.3f}s log={case.log_file}"
        )
        if case.executed_test_count is not None:
            line += f" executedTestCount={case.executed_test_count}"
        if case.failed_test_count is not None:
            line += f" failedTestCount={case.failed_test_count}"
        if case.failure_message:
            line += f" failure={_failure_excerpt(case)}"
        lines.append(line)
    (report_dir / "summary.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")


def _write_failures_text(report_dir: Path, generated_at: str, cases: List[OhosTestCaseResult]) -> None:
    failures = _failed_cases(cases)
    lines = [
        "Compose OHOS failure details",
        f"Generated at: {generated_at}",
        f"Failure count: {len(failures)}",
    ]
    if not failures:
        lines.extend(["", "No failures"])
    for index, case in enumerate(failures, start=1):
        failure_context = _ANSI_ESCAPE.sub("", _redacted_failure_message(case)).strip()
        block = [
            "",
            f"[{index}] {case.name}",
            f"gate={case.gate}",
            f"mode={case.mode}",
            f"modules={case.modules}",
            f"rendererBackend={case.renderer_backend}",
            f"device={_redacted_device(case.device) or '-'}",
            f"executionState={case.normalized_execution_state()}",
            f"log={case.log_file}",
        ]
        if case.executed_test_count is not None:
            block.append(f"executedTestCount={case.executed_test_count}")
        if case.failed_test_count is not None:
            block.append(f"failedTestCount={case.failed_test_count}")
        block.extend(
            [
                "Root-cause summary:",
                _failure_excerpt(case),
                "Context kept in the report:",
                failure_context or "No failure reason recorded. See the case log",
            ]
        )
        lines.extend(block)
    (report_dir / "failures.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")


def _write_junit_xml(
    report_dir: Path,
    generated_at: str,
    cases: List[OhosTestCaseResult],
    artifacts: List[OhosTestArtifact],
    provenance: dict,
) -> None:
    totals = _totals(cases)
    suite = ET.Element(
        "testsuite",
        {
            "name": "compose-ohos",
            "tests": str(totals["total"]),
            "failures": str(totals["failed"]),
            "skipped": str(totals["skipped"]),
            "errors": "0",
            "time": f"{totals['durationSec']:.3f}",
            "timestamp": generated_at,
        },
    )
    suite_properties = ET.SubElement(suite, "properties")
    for artifact in artifacts:
        ET.SubElement(
            suite_properties,
            "property",
            {
                "name": f"artifact.{artifact.name}.sha256",
                "value": artifact.sha256,
            },
        )
    if provenance:
        ET.SubElement(
            suite_properties,
            "property",
            {
                "name": "backend.provenance",
                "value": json.dumps(
                    _redact_json_value(provenance),
                    ensure_ascii=False,
                    sort_keys=True,
                ),
            },
        )
    for case in cases:
        testcase = ET.SubElement(
            suite,
            "testcase",
            {
                "classname": f"compose.ohos.{case.gate}",
                "name": case.name,
                "time": f"{max(0.0, case.duration_sec):.3f}",
            },
        )
        ET.SubElement(testcase, "properties")
        properties = testcase.find("properties")
        assert properties is not None
        properties_rows = [
            ("gate", case.gate),
            ("mode", case.mode),
            ("modules", case.modules),
            ("rendererBackend", case.renderer_backend),
            ("device", _redacted_device(case.device)),
            ("logFile", case.log_file),
            ("executionState", case.normalized_execution_state()),
        ]
        if case.executed_test_count is not None:
            properties_rows.append(
                ("executedTestCount", str(case.executed_test_count))
            )
        if case.failed_test_count is not None:
            properties_rows.append(
                ("failedTestCount", str(case.failed_test_count))
            )
        for key, value in properties_rows:
            ET.SubElement(properties, "property", {"name": key, "value": value})
        status = case.normalized_status()
        if status == "FAIL":
            failure_message = _redacted_failure_message(case)
            failure = ET.SubElement(
                testcase,
                "failure",
                {"message": failure_message or "OHOS test gate failed"},
            )
            failure.text = failure_message or "OHOS test gate failed"
        elif status == "SKIP":
            skipped = ET.SubElement(testcase, "skipped")
            skipped.text = _redacted_failure_message(case) or "OHOS test gate skipped"
    ET.ElementTree(suite).write(
        str(report_dir / "TEST-compose-ohos.xml"),
        encoding="utf-8",
        xml_declaration=True,
    )


def _validate_case_counts(case: OhosTestCaseResult) -> None:
    """Validate the executed/failed count pair BEFORE any file is written.

    The pair must be both absent or both present; when present each must be a real
    int (not bool), >= 0, and failed <= executed. A partial or illegal pair can
    never produce a half-written report.
    """
    executed = case.executed_test_count
    failed = case.failed_test_count
    if executed is None and failed is None:
        return
    if (executed is None) != (failed is None):
        raise ValueError(
            f"OHOS report case {case.name!r} mismatched count presence: "
            f"executedTestCount={executed!r} failedTestCount={failed!r} "
            "(both must be present or both absent)"
        )
    for value, label in ((executed, "executedTestCount"), (failed, "failedTestCount")):
        if isinstance(value, bool):
            raise ValueError(
                f"OHOS report case {case.name!r} {label} must be an int, not bool: {value!r}"
            )
        if not isinstance(value, int):
            raise ValueError(
                f"OHOS report case {case.name!r} {label} must be an int: {value!r}"
            )
        if value < 0:
            raise ValueError(
                f"OHOS report case {case.name!r} {label} must be >= 0: {value!r}"
            )
    if failed > executed:
        raise ValueError(
            f"OHOS report case {case.name!r} failedTestCount={failed} > "
            f"executedTestCount={executed}"
        )


def write_ohos_test_report(
    report_dir: Path,
    cases: Iterable[OhosTestCaseResult],
    artifacts: Iterable[OhosTestArtifact] = (),
    provenance: Optional[dict] = None,
) -> None:
    case_list = list(cases)
    if not case_list:
        case_list.append(
            OhosTestCaseResult(
                name="report.empty",
                status="FAIL",
                duration_sec=0.0,
                gate="report",
                mode="",
                modules="",
                renderer_backend="",
                device="",
                failure_message="No OHOS test cases were recorded",
            )
        )
    # Fail loud BEFORE touching the filesystem: validate every case's status,
    # executionState, and executed/failed count pair so an illegal value can
    # never produce a partial report.
    for case in case_list:
        case.normalized_status()
        case.normalized_execution_state()
        _validate_case_counts(case)
    report_dir.mkdir(parents=True, exist_ok=True)
    _write_case_logs(report_dir, case_list)
    generated_at = _iso_now()
    artifact_list = list(artifacts)
    provenance_value = provenance or {}
    _write_summary_json(
        report_dir,
        generated_at,
        case_list,
        artifact_list,
        provenance_value,
    )
    _write_summary_text(
        report_dir,
        generated_at,
        case_list,
        artifact_list,
        provenance_value,
    )
    _write_failures_text(report_dir, generated_at, case_list)
    _write_junit_xml(
        report_dir,
        generated_at,
        case_list,
        artifact_list,
        provenance_value,
    )


class OhosTestReportRecorder:
    def __init__(self, report_dir: Optional[Path]):
        self.report_dir = report_dir
        self.cases: List[OhosTestCaseResult] = []
        self.artifacts: List[OhosTestArtifact] = []
        self.provenance: dict = {}

    def add_case(self, case: OhosTestCaseResult) -> None:
        self.cases.append(case)

    def add_artifact(self, artifact: OhosTestArtifact) -> None:
        for existing in self.artifacts:
            if existing.name == artifact.name:
                if existing != artifact:
                    raise ValueError(
                        f"Conflicting OHOS report artifact metadata: {artifact.name}"
                    )
                return
        self.artifacts.append(artifact)

    def set_provenance(self, provenance: dict) -> None:
        if self.provenance and self.provenance != provenance:
            raise ValueError("Conflicting OHOS backend provenance")
        self.provenance = provenance

    def write(self) -> None:
        if self.report_dir is None:
            return
        write_ohos_test_report(
            self.report_dir,
            self.cases,
            self.artifacts,
            self.provenance,
        )
