#!/usr/bin/env python3
# Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""Select fresh HAP outputs and preserve backend-isolated, content-addressed artifacts."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable

from ohos_test_common import GateError


MANIFEST_NAME = "manifest.json"
_OUTPUTS = {
    "main": (
        Path("entry/build/default/outputs/default/entry-default-signed.hap"),
        Path("entry/build/default/outputs/default/entry-default-unsigned.hap"),
    ),
    "test": (
        Path("entry/build/default/outputs/ohosTest/entry-ohosTest-signed.hap"),
        Path("entry/build/default/outputs/ohosTest/entry-ohosTest-unsigned.hap"),
    ),
}


@dataclass(frozen=True)
class HapArtifact:
    role: str
    path: Path
    sha256: str
    size_bytes: int
    signing_status: str
    signer_identity_sha256: str


def normalize_test_modules(test_modules: str | Iterable[str]) -> tuple[str, ...]:
    raw_modules = (
        test_modules.split(",")
        if isinstance(test_modules, str)
        else list(test_modules)
    )
    modules = sorted({module.strip() for module in raw_modules if module.strip()})
    if not modules:
        raise GateError("HAP artifact manifest test modules must not be empty")
    if "all" in modules and len(modules) != 1:
        raise GateError("HAP artifact manifest cannot combine all with other modules")
    return tuple(modules)


def normalized_hap_build_configuration(
    test_modules: str | Iterable[str],
    build_mode: str,
    core_renderer_backend: str,
) -> dict:
    normalized_build_mode = build_mode.strip().lower()
    normalized_core_backend = core_renderer_backend.strip().lower()
    if normalized_build_mode not in {"debug", "release"}:
        raise GateError(f"Unsupported HAP build mode: {build_mode}")
    if normalized_core_backend not in {"both", "fusion-renderer", "skia"}:
        raise GateError(
            f"Unsupported HAP core renderer backend: {core_renderer_backend}"
        )
    return {
        "testModules": list(normalize_test_modules(test_modules)),
        "buildMode": normalized_build_mode,
        "coreRendererBackend": normalized_core_backend,
    }


def _validate_renderer_backend(renderer_backend: str) -> str:
    normalized = renderer_backend.strip().lower()
    if normalized not in {"fusion-renderer", "skia"}:
        raise GateError(
            f"Unsupported HAP renderer backend: {renderer_backend}"
        )
    return normalized


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _is_symlink(path: Path) -> bool:
    return path.is_symlink()


def _fresh(path: Path, build_start_ns: int) -> bool:
    if _is_symlink(path):
        return False
    return path.is_file() and path.stat().st_mtime_ns >= build_start_ns


def select_fresh_hap_output(
    role: str,
    signed_path: Path,
    unsigned_path: Path,
    build_start_ns: int,
) -> tuple[Path, str]:
    """Prefer a fresh signed output, never a stale signed file over fresh unsigned."""
    if _fresh(signed_path, build_start_ns):
        return signed_path, "signed"
    if _fresh(unsigned_path, build_start_ns):
        return unsigned_path, "unsigned"
    raise GateError(
        f"Current HAP build did not produce a fresh {role} artifact "
        f"(signed={signed_path.name}, unsigned={unsigned_path.name})"
    )


def _copy_content_addressed(source: Path, target: Path, expected_sha256: str) -> None:
    if _is_symlink(source):
        raise GateError(f"Content-addressed HAP source is a symlink: {source.name}")
    if _is_symlink(target):
        raise GateError(
            f"Content-addressed HAP archive target is a symlink: {target.name}"
        )
    if target.exists():
        if not target.is_file() or sha256_file(target) != expected_sha256:
            raise GateError(
                f"Content-addressed HAP archive collision: {target.name}"
            )
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(source, target)
    if sha256_file(target) != expected_sha256:
        raise GateError(f"Archived HAP hash mismatch: {target.name}")


def _bundle_name(path: Path) -> str:
    try:
        with zipfile.ZipFile(path) as hap:
            module_json = json.loads(hap.read("module.json").decode("utf-8"))
    except (OSError, KeyError, ValueError, zipfile.BadZipFile) as error:
        raise GateError(f"Cannot read bundleName from {path.name}: {error}") from error
    bundle_name = str(module_json.get("app", {}).get("bundleName", "")).strip()
    if not bundle_name:
        raise GateError(f"HAP module.json has no bundleName: {path.name}")
    return bundle_name


def capture_fresh_hap_artifacts(
    hap_dir: Path,
    renderer_backend: str,
    build_start_ns: int,
    test_modules: str | Iterable[str],
    build_mode: str,
    core_renderer_backend: str,
) -> Path:
    build_configuration = normalized_hap_build_configuration(
        test_modules,
        build_mode,
        core_renderer_backend,
    )
    normalized_backend = _validate_renderer_backend(renderer_backend)
    archive_dir = hap_dir / "entry/build/ohos-test-artifacts" / normalized_backend
    artifacts: list[HapArtifact] = []
    for role, (signed_relative, unsigned_relative) in _OUTPUTS.items():
        source, signing_status = select_fresh_hap_output(
            role,
            hap_dir / signed_relative,
            hap_dir / unsigned_relative,
            build_start_ns,
        )
        digest = sha256_file(source)
        target = archive_dir / f"{role}-{signing_status}-{digest}.hap"
        _copy_content_addressed(source, target, digest)
        signer_identity_sha256 = ""
        if signing_status == "signed":
            verifier_status, leaf_hash = signer_leaf_certificate_sha256(target)
            if verifier_status != "verified" or not re.fullmatch(
                r"[0-9a-f]{64}", leaf_hash
            ):
                raise GateError(
                    f"Signed HAP was not accepted by hap-sign-tool verify-app: "
                    f"{source.name} (status={verifier_status})"
                )
            signer_identity_sha256 = leaf_hash
        artifacts.append(
            HapArtifact(
                role=role,
                path=target,
                sha256=digest,
                size_bytes=target.stat().st_size,
                signing_status=signing_status,
                signer_identity_sha256=signer_identity_sha256,
            )
        )

    bundle_names = {_bundle_name(artifact.path) for artifact in artifacts}
    if len(bundle_names) != 1:
        raise GateError(
            "Main/test HAP bundleName mismatch: " + ", ".join(sorted(bundle_names))
        )
    manifest = {
        "schemaVersion": 2,
        "rendererBackend": normalized_backend,
        "bundleName": next(iter(bundle_names)),
        "buildConfiguration": build_configuration,
        "buildReportReference": {
            "status": "unavailable",
            "reason": "build-report-not-recorded",
        },
        "artifacts": [
            {
                "role": artifact.role,
                "path": artifact.path.relative_to(hap_dir).as_posix(),
                "sha256": artifact.sha256,
                "sizeBytes": artifact.size_bytes,
                "signingStatus": artifact.signing_status,
                "signerIdentitySha256": artifact.signer_identity_sha256,
            }
            for artifact in artifacts
        ],
    }
    archive_dir.mkdir(parents=True, exist_ok=True)
    manifest_path = archive_dir / MANIFEST_NAME
    manifest_path.write_text(
        json.dumps(manifest, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    return manifest_path


def load_hap_artifact_manifest(
    hap_dir: Path,
    renderer_backend: str,
    expected_test_modules: str | Iterable[str],
    expected_build_mode: str,
    expected_core_renderer_backend: str,
) -> tuple[str, list[HapArtifact]]:
    normalized_backend = _validate_renderer_backend(renderer_backend)
    archive_dir = hap_dir / "entry/build/ohos-test-artifacts" / normalized_backend
    manifest_path = archive_dir / MANIFEST_NAME
    try:
        payload = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise GateError(
            f"Backend-isolated HAP manifest unavailable for {normalized_backend}: "
            f"{manifest_path}"
        ) from error
    if payload.get("schemaVersion") != 2:
        raise GateError(
            "Backend-isolated HAP manifest schema mismatch: "
            f"expected=2 actual={payload.get('schemaVersion')}"
        )
    if payload.get("rendererBackend") != normalized_backend:
        raise GateError(
            "Backend-isolated HAP manifest renderer mismatch: "
            f"expected={normalized_backend} actual={payload.get('rendererBackend')}"
        )
    expected_build_configuration = normalized_hap_build_configuration(
        expected_test_modules,
        expected_build_mode,
        expected_core_renderer_backend,
    )
    if payload.get("buildConfiguration") != expected_build_configuration:
        raise GateError(
            "Backend-isolated HAP manifest build configuration mismatch: "
            f"expected={expected_build_configuration} "
            f"actual={payload.get('buildConfiguration')}"
        )
    expected_archive_parent = Path("entry/build/ohos-test-artifacts") / normalized_backend
    artifacts: list[HapArtifact] = []
    roles: list[str] = []
    for entry in payload.get("artifacts", []):
        role = str(entry.get("role", ""))
        relative_path = Path(str(entry.get("path", "")))
        if relative_path.is_absolute() or ".." in relative_path.parts:
            raise GateError(f"Unsafe HAP manifest path for role {role}")
        if relative_path.parent != expected_archive_parent:
            raise GateError(f"HAP manifest path outside backend archive dir for {role}")
        digest = str(entry.get("sha256", ""))
        manifest_signing_status = str(entry.get("signingStatus", ""))
        if not re.fullmatch(r"[0-9a-f]{64}", digest):
            raise GateError(f"Backend-isolated HAP manifest verification failed for {role}")
        expected_name = f"{role}-{manifest_signing_status}-{digest}.hap"
        path = hap_dir / relative_path
        if _is_symlink(path):
            raise GateError(f"HAP manifest path is a symlink for {role}")
        if not path.is_file() or path.name != expected_name:
            raise GateError(f"Backend-isolated HAP manifest verification failed for {role}")
        resolved_parent = path.parent.resolve()
        resolved_archive_dir = archive_dir.resolve()
        try:
            resolved_parent.relative_to(resolved_archive_dir)
        except ValueError:
            raise GateError(f"HAP manifest path outside backend archive dir for {role}")
        if resolved_parent != resolved_archive_dir:
            raise GateError(f"HAP manifest path parent is not backend archive dir for {role}")
        current = archive_dir
        while current != current.parent:
            if _is_symlink(current):
                raise GateError(
                    f"Backend archive dir path chain contains a symlink at {current}"
                )
            current = current.parent
        if (
            sha256_file(path) != digest
            or path.stat().st_size != int(entry.get("sizeBytes", -1))
        ):
            raise GateError(f"Backend-isolated HAP manifest verification failed for {role}")
        manifest_signer_identity = str(entry.get("signerIdentitySha256", ""))
        recomputed_signer_identity = ""
        derived_signing_status = "unsigned"
        if manifest_signing_status == "signed":
            verifier_status, leaf_hash = signer_leaf_certificate_sha256(path)
            if (
                verifier_status != "verified"
                or not re.fullmatch(r"[0-9a-f]{64}", leaf_hash)
                or leaf_hash != manifest_signer_identity
            ):
                raise GateError(
                    f"Backend-isolated HAP verifier rejected signed artifact {role} "
                    f"(status={verifier_status})"
                )
            recomputed_signer_identity = leaf_hash
            derived_signing_status = "signed"
        elif manifest_signing_status == "unsigned":
            if manifest_signer_identity:
                raise GateError(
                    f"Unsigned HAP manifest carries signing material for {role}"
                )
        else:
            raise GateError(
                f"Backend-isolated HAP manifest has unsupported signing status "
                f"for {role}: {manifest_signing_status}"
            )
        roles.append(role)
        artifacts.append(
            HapArtifact(
                role=role,
                path=path,
                sha256=digest,
                size_bytes=path.stat().st_size,
                signing_status=derived_signing_status,
                signer_identity_sha256=recomputed_signer_identity,
            )
        )
    if sorted(roles) != sorted(_OUTPUTS):
        raise GateError(
            f"Backend-isolated HAP manifest roles mismatch: {sorted(roles)}"
        )
    bundle_name = str(payload.get("bundleName", "")).strip()
    actual_bundle_names = {_bundle_name(artifact.path) for artifact in artifacts}
    if len(actual_bundle_names) != 1 or bundle_name not in actual_bundle_names:
        raise GateError("Backend-isolated HAP manifest bundleName verification failed")
    return bundle_name, artifacts


def record_build_report_reference(
    hap_dir: Path,
    renderer_backend: str,
    report_dir: Path,
    workspace_root: Path,
    artifacts: list[HapArtifact],
) -> dict:
    normalized_backend = _validate_renderer_backend(renderer_backend)
    manifest_path = (
        hap_dir
        / "entry/build/ohos-test-artifacts"
        / normalized_backend
        / MANIFEST_NAME
    )
    payload = json.loads(manifest_path.read_text(encoding="utf-8"))
    try:
        relative_summary = (report_dir / "summary.json").resolve().relative_to(
            workspace_root.resolve()
        )
    except ValueError:
        reference = {
            "status": "unavailable",
            "reason": "build-report-outside-workspace",
        }
    else:
        reference = {
            "status": "available",
            "summaryPath": relative_summary.as_posix(),
            "hapSha256": {
                artifact.role: artifact.sha256
                for artifact in artifacts
            },
        }
    payload["buildReportReference"] = reference
    manifest_path.write_text(
        json.dumps(payload, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    return reference


def load_build_report_reference(
    hap_dir: Path,
    renderer_backend: str,
    workspace_root: Path,
    artifacts: list[HapArtifact],
) -> dict:
    normalized_backend = _validate_renderer_backend(renderer_backend)
    manifest_path = (
        hap_dir
        / "entry/build/ohos-test-artifacts"
        / normalized_backend
        / MANIFEST_NAME
    )
    payload = json.loads(manifest_path.read_text(encoding="utf-8"))
    reference = payload.get("buildReportReference", {})
    if reference.get("status") != "available":
        return {
            "status": "unavailable",
            "reason": str(
                reference.get("reason", "build-report-reference-unavailable")
            ),
        }
    relative_summary = Path(str(reference.get("summaryPath", "")))
    if relative_summary.is_absolute() or ".." in relative_summary.parts:
        raise GateError("Unsafe build report provenance reference")
    expected_hashes = {
        artifact.role: artifact.sha256
        for artifact in artifacts
    }
    if reference.get("hapSha256") != expected_hashes:
        raise GateError("Build report provenance HAP hash reference mismatch")
    summary_path = workspace_root / relative_summary
    try:
        summary = json.loads(summary_path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise GateError("Referenced build provenance summary is unavailable") from error
    summary_hashes: dict[str, str] = {}
    for entry in summary.get("artifacts", []):
        name = str(entry.get("name", ""))
        if not name.startswith("hap."):
            continue
        role = name.removeprefix("hap.")
        relative_artifact = Path(str(entry.get("path", "")))
        digest = str(entry.get("sha256", ""))
        if (
            role in summary_hashes
            or relative_artifact.is_absolute()
            or ".." in relative_artifact.parts
            or not re.fullmatch(r"[0-9a-f]{64}", digest)
        ):
            raise GateError("Referenced build provenance artifact metadata is invalid")
        archived_artifact = summary_path.parent / relative_artifact
        if (
            not archived_artifact.is_file()
            or sha256_file(archived_artifact) != digest
            or archived_artifact.stat().st_size
            != int(entry.get("sizeBytes", -1))
        ):
            raise GateError("Referenced build provenance HAP archive verification failed")
        summary_hashes[role] = digest
    if (
        summary.get("result") != "PASS"
        or summary.get("provenance", {}).get("rendererBackend")
        != normalized_backend
        or summary_hashes != expected_hashes
    ):
        raise GateError("Referenced build provenance summary verification failed")
    return {
        "status": "available",
        "summaryPath": relative_summary.as_posix(),
        "hapSha256": expected_hashes,
    }


def extract_leaf_certificate_sha256_from_verifier_output(output: str) -> str:
    blocks = re.split(r"certificate #\d+ \++", output)
    certificates: list[dict[str, str]] = []
    for block in blocks[1:]:
        subject = re.search(r"(?m)^.*?\bSubject:\s*(.+)$", block)
        issuer = re.search(r"(?m)^.*?\bIssuer:\s*(.+)$", block)
        fingerprint = re.search(
            r"(?m)^.*?\bSHA256:\s*([0-9A-Fa-f:]{64,95})\s*$",
            block,
        )
        if subject and issuer and fingerprint:
            normalized_fingerprint = fingerprint.group(1).replace(":", "").lower()
            if re.fullmatch(r"[0-9a-f]{64}", normalized_fingerprint):
                certificates.append(
                    {
                        "subject": subject.group(1).strip(),
                        "issuer": issuer.group(1).strip(),
                        "sha256": normalized_fingerprint,
                    }
                )
    if not certificates:
        return ""
    if len(certificates) == 1:
        return certificates[0]["sha256"]
    issuer_subjects = {certificate["issuer"] for certificate in certificates}
    leaf_candidates = [
        certificate
        for certificate in certificates
        if certificate["subject"] not in issuer_subjects
    ]
    if len(leaf_candidates) != 1:
        return ""
    return leaf_candidates[0]["sha256"]


def _find_hap_sign_tool() -> Path | None:
    candidates: list[Path] = []
    for variable in ("OHOS_SDK_HOME", "DEVECO_SDK_HOME"):
        value = os.environ.get(variable, "").strip()
        if value:
            root = Path(value)
            candidates.extend(
                [
                    root / "toolchains/lib/hap-sign-tool.jar",
                    root / "openharmony/toolchains/lib/hap-sign-tool.jar",
                    root / "default/openharmony/toolchains/lib/hap-sign-tool.jar",
                ]
            )
    candidates.append(
        Path(
            "/Applications/DevEco-Studio.app/Contents/sdk/default/"
            "openharmony/toolchains/lib/hap-sign-tool.jar"
        )
    )
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


def signer_leaf_certificate_sha256(path: Path) -> tuple[str, str]:
    """Return (status, public leaf certificate SHA-256) without persisting cert/profile."""
    sign_tool = _find_hap_sign_tool()
    if sign_tool is None or not Path("/dev/null").exists():
        return "unavailable", ""
    probe_dir = path.parent / ".signing-verifier"
    probe_dir.mkdir(parents=True, exist_ok=True)
    cert_sink = probe_dir / "certificate-chain.cer"
    profile_sink = probe_dir / "profile.p7b"
    pre_sinks_ok = True
    for sink in (cert_sink, profile_sink):
        if not sink.exists():
            try:
                sink.symlink_to("/dev/null")
            except OSError:
                pre_sinks_ok = False
                break
        if not sink.is_symlink() or sink.resolve() != Path("/dev/null"):
            pre_sinks_ok = False
            break
    if not pre_sinks_ok:
        return "unavailable", ""
    try:
        result = subprocess.run(
            [
                "java",
                "-jar",
                str(sign_tool),
                "verify-app",
                "-inFile",
                str(path),
                "-outCertChain",
                str(cert_sink),
                "-outProfile",
                str(profile_sink),
            ],
            text=True,
            errors="replace",
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            check=False,
        )
    except OSError:
        return "unavailable", ""
    for sink in (cert_sink, profile_sink):
        if not sink.is_symlink() or sink.resolve() != Path("/dev/null"):
            return "unavailable", ""
    if result.returncode != 0 or "verify-app success" not in result.stdout:
        return "unavailable", ""
    fingerprint = extract_leaf_certificate_sha256_from_verifier_output(result.stdout)
    return ("verified", fingerprint) if fingerprint else ("unavailable", "")


def native_library_hashes(path: Path) -> list[dict]:
    hashes: list[dict] = []
    try:
        with zipfile.ZipFile(path) as hap:
            for entry in sorted(hap.infolist(), key=lambda item: item.filename):
                if (
                    not entry.is_dir()
                    and entry.filename.startswith("libs/arm64-v8a/")
                    and entry.filename.endswith(".so")
                ):
                    digest = hashlib.sha256(hap.read(entry)).hexdigest()
                    hashes.append(
                        {
                            "path": entry.filename,
                            "sha256": digest,
                            "sizeBytes": entry.file_size,
                        }
                    )
    except (OSError, zipfile.BadZipFile) as error:
        raise GateError(f"Cannot inspect native libraries in {path.name}: {error}") from error
    required = {"libs/arm64-v8a/libkn.so", "libs/arm64-v8a/libskikobridge.so"}
    actual = {entry["path"] for entry in hashes}
    missing = sorted(required.difference(actual))
    if missing:
        raise GateError(
            f"HAP is missing required native libraries: {', '.join(missing)}"
        )
    return hashes


def archive_hap_provenance_for_report(
    report_dir: Path,
    renderer_backend: str,
    bundle_name: str,
    artifacts: list[HapArtifact],
    test_modules: str | Iterable[str],
    build_mode: str,
    core_renderer_backend: str,
    requested_tier: str,
    archive_haps: bool,
    build_report_reference: dict | None = None,
):
    """Optionally archive HAPs and always return safe artifact/provenance metadata."""
    from ohos_test_report import OhosTestArtifact

    normalized_backend = _validate_renderer_backend(renderer_backend)

    report_artifacts: list[OhosTestArtifact] = []
    hap_provenance: list[dict] = []
    native_libraries: list[dict] = []
    for artifact in artifacts:
        relative_path = Path("artifacts/hap") / artifact.path.name
        if archive_haps:
            archived_path = report_dir / relative_path
            _copy_content_addressed(artifact.path, archived_path, artifact.sha256)
            report_artifacts.append(
                OhosTestArtifact(
                    name=f"hap.{artifact.role}",
                    path=relative_path.as_posix(),
                    sha256=artifact.sha256,
                    size_bytes=artifact.size_bytes,
                )
            )
        signing_status = "unavailable"
        signer_identity_status = "unavailable"
        signer_identity_fingerprint = ""
        if artifact.signing_status == "unsigned":
            signing_status = "unsigned"
            signer_identity_status = "unsigned"
        elif artifact.signing_status == "signed" and artifact.signer_identity_sha256:
            signing_status = "signed"
            signer_identity_status = "verified"
            signer_identity_fingerprint = artifact.signer_identity_sha256
        else:
            raise GateError(
                f"Signed HAP artifact lacks a verified signer identity: {artifact.role}"
            )
        hap_provenance.append(
            {
                "role": artifact.role,
                "sha256": artifact.sha256,
                "sizeBytes": artifact.size_bytes,
                "archivePath": relative_path.as_posix() if archive_haps else "",
                "signing": {
                    "status": signing_status,
                    "signerIdentityStatus": signer_identity_status,
                    "signerIdentityType": "leaf-certificate-sha256",
                    "signerIdentitySha256": signer_identity_fingerprint,
                },
            }
        )
        if artifact.role == "main":
            native_libraries = native_library_hashes(artifact.path)
    provenance = {
        "rendererBackend": normalized_backend,
        "bundleName": bundle_name,
        "requestedTier": requested_tier,
        "buildConfiguration": normalized_hap_build_configuration(
            test_modules,
            build_mode,
            core_renderer_backend,
        ),
        "hapStorage": (
            {
                "status": "archived-in-this-report",
            }
            if archive_haps
            else {
                "status": "referenced-from-build-report",
                "buildReportReference": build_report_reference
                or {
                    "status": "unavailable",
                    "reason": "build-report-reference-unavailable",
                },
            }
        ),
        "haps": hap_provenance,
        "nativeLibraries": native_libraries,
    }
    return report_artifacts, provenance


def _parse_args(argv: Iterable[str] | None = None):
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["capture"])
    parser.add_argument("--hap-dir", type=Path, required=True)
    parser.add_argument("--renderer-backend", required=True)
    parser.add_argument("--build-start-ns", type=int, required=True)
    parser.add_argument("--modules", required=True)
    parser.add_argument("--build-mode", required=True)
    parser.add_argument("--core-renderer-backend", required=True)
    return parser.parse_args(argv)


def main(argv: Iterable[str] | None = None) -> int:
    args = _parse_args(argv)
    manifest = capture_fresh_hap_artifacts(
        args.hap_dir.resolve(),
        args.renderer_backend,
        args.build_start_ns,
        args.modules,
        args.build_mode,
        args.core_renderer_backend,
    )
    print(f"Backend-isolated HAP manifest: {manifest}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
