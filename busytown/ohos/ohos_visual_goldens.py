#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""Golden image placement policy for OHOS rendering visual tests."""

from __future__ import annotations

import re
from dataclasses import dataclass
from pathlib import Path
from typing import Optional, Tuple

from ohos_test_common import GateError, RENDERER_BACKENDS


SHARED_GOLDEN_SCOPE = "shared"
BACKEND_GOLDEN_SCOPE = "backend-specific"
BACKEND_GOLDEN_DIRECTORIES = {
    "fusion-renderer": "fusion-renderer",
    "skia": "skia",
}
SCREEN_SIZE_DIR_RE = re.compile(r"^[1-9][0-9]*x[1-9][0-9]*$")


@dataclass(frozen=True)
class VisualGoldenPolicy:
    golden_id: str
    scope: str
    required_renderer_backends: Tuple[str, ...]
    selected_path: Optional[Path]
    selected_dir: Optional[Path] = None

    @property
    def applies_to_current_backend(self) -> bool:
        return self.selected_path is not None


def sanitize_golden_id(value: str) -> str:
    if not value:
        raise ValueError("golden id is empty")
    allowed = set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-")
    if any(ch not in allowed for ch in value):
        raise ValueError(
            f"Golden id '{value}' is invalid. Allowed characters: A-Za-z0-9_-"
        )
    return value


def golden_id_for_case_id(case_id: str) -> str:
    return sanitize_golden_id(case_id.replace(".", "_"))


def _screen_sized_paths(base_dir: Path, file_name: str) -> list[Path]:
    if not base_dir.is_dir():
        return []
    return sorted(
        path / file_name
        for path in base_dir.iterdir()
        if path.is_dir() and SCREEN_SIZE_DIR_RE.match(path.name) and (path / file_name).is_file()
    )


def resolve_visual_golden_policy(
    golden_root: Path,
    golden_id: str,
    renderer_backend: str,
    update_goldens: bool = False,
) -> VisualGoldenPolicy:
    """Resolve whether a case uses one shared golden or backend-specific goldens.

    A PNG directly under ``golden_root`` is shared by every renderer backend. A PNG under
    ``golden_root/<renderer-backend>/`` is only asserted by that backend. Shared and
    backend-specific files for the same id are rejected as ambiguous.
    """

    golden_id = sanitize_golden_id(golden_id)
    if renderer_backend not in BACKEND_GOLDEN_DIRECTORIES:
        raise GateError(f"Unknown renderer backend for visual golden: {renderer_backend}")

    file_name = f"{golden_id}.png"
    shared_path = golden_root / file_name
    shared_screen_paths = _screen_sized_paths(golden_root, file_name)
    backend_paths = {
        backend: golden_root / directory / file_name
        for backend, directory in BACKEND_GOLDEN_DIRECTORIES.items()
    }
    backend_screen_paths = {
        backend: _screen_sized_paths(golden_root / directory, file_name)
        for backend, directory in BACKEND_GOLDEN_DIRECTORIES.items()
    }
    candidates = [shared_path, *backend_paths.values()]
    malformed = [path for path in candidates if path.exists() and not path.is_file()]
    if malformed:
        raise GateError(
            f"Visual golden path must be a PNG file for {golden_id}: "
            + ", ".join(str(path) for path in malformed)
        )

    existing_backend_paths = {
        backend: path for backend, path in backend_paths.items() if path.is_file()
    }
    existing_backend_screen_paths = {
        backend: paths for backend, paths in backend_screen_paths.items() if paths
    }
    if update_goldens:
        backend_dir = golden_root / BACKEND_GOLDEN_DIRECTORIES[renderer_backend]
        return VisualGoldenPolicy(
            golden_id=golden_id,
            scope=BACKEND_GOLDEN_SCOPE,
            required_renderer_backends=(renderer_backend,),
            selected_path=backend_paths[renderer_backend],
            selected_dir=backend_dir,
        )

    selected_backend_path = existing_backend_paths.get(renderer_backend)
    if selected_backend_path is None and backend_screen_paths[renderer_backend]:
        selected_backend_path = backend_screen_paths[renderer_backend][0]
    if selected_backend_path is not None:
        required_backends = set(existing_backend_paths) | set(existing_backend_screen_paths)
        return VisualGoldenPolicy(
            golden_id=golden_id,
            scope=BACKEND_GOLDEN_SCOPE,
            required_renderer_backends=tuple(
                backend for backend in RENDERER_BACKENDS if backend in required_backends
            ),
            selected_path=selected_backend_path,
            selected_dir=golden_root / BACKEND_GOLDEN_DIRECTORIES[renderer_backend],
        )

    has_shared = shared_path.is_file() or bool(shared_screen_paths)
    has_backend_specific = bool(existing_backend_paths) or bool(existing_backend_screen_paths)
    if has_shared and has_backend_specific:
        raise GateError(
            f"Ambiguous visual golden placement for {golden_id}: shared={shared_path} "
            f"sharedScreenSized={','.join(str(path) for path in shared_screen_paths)} "
            f"backendSpecific={','.join(str(path) for path in existing_backend_paths.values())} "
            f"backendScreenSized={','.join(str(path) for paths in existing_backend_screen_paths.values() for path in paths)}. "
            "Keep either shared PNGs or backend-specific PNGs, not both."
        )

    if has_shared:
        return VisualGoldenPolicy(
            golden_id=golden_id,
            scope=SHARED_GOLDEN_SCOPE,
            required_renderer_backends=tuple(RENDERER_BACKENDS),
            selected_path=shared_path if shared_path.is_file() else shared_screen_paths[0],
            selected_dir=golden_root,
        )

    if has_backend_specific:
        required_backends = set(existing_backend_paths) | set(existing_backend_screen_paths)
        return VisualGoldenPolicy(
            golden_id=golden_id,
            scope=BACKEND_GOLDEN_SCOPE,
            required_renderer_backends=tuple(
                backend for backend in RENDERER_BACKENDS if backend in required_backends
            ),
            selected_path=None,
            selected_dir=golden_root / BACKEND_GOLDEN_DIRECTORIES[renderer_backend],
        )

    expected_paths = [shared_path, *backend_paths.values()]
    raise GateError(
        f"Missing visual golden for {golden_id}. Expected one of screen-sized or legacy paths under: "
        + ", ".join(str(path) for path in expected_paths)
    )
