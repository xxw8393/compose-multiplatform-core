#!/usr/bin/env python3
# Copyright (c) 2026 Huawei Device Co., Ltd.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

"""Host-only regression checks for the CPF-CMP version header generator."""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile

from ohos_test_common import GateError, ROOT_DIR, log


VERSION_SCRIPT = (
    ROOT_DIR
    / "compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/cpp/write_cpf_cmp_version.cmake"
)
VERSION_ENVIRONMENT_KEYS = (
    "COMPOSE_CUSTOM_VERSION",
    "DEPLOY_VERSION_EFFECTIVE",
    "DEPLOY_VERSION",
)
PUBLICATION_KEY = "jetbrains.publication.version.COMPOSE"


def _find_cmake() -> str:
    explicit = os.environ.get("CMAKE_COMMAND")
    if explicit:
        executable = shutil.which(os.path.expanduser(explicit))
        if executable:
            return executable
        raise GateError("vendor info self-test: CMAKE_COMMAND is not an executable")
    executable = shutil.which("cmake")
    if executable:
        return executable
    sdk_home = os.environ.get("OHOS_SDK_HOME")
    if sdk_home:
        name = "cmake.exe" if os.name == "nt" else "cmake"
        executable = shutil.which(str(Path(sdk_home) / "native/build-tools/cmake/bin" / name))
        if executable:
            return executable
    raise GateError(
        "vendor info self-test: CMake is required; set CMAKE_COMMAND, "
        "add cmake to PATH, or set OHOS_SDK_HOME"
    )


def run_vendor_info_self_test() -> None:
    cmake = _find_cmake()
    environment = {
        key: value for key, value in os.environ.items()
        if key not in VERSION_ENVIRONMENT_KEYS
    }
    custom, effective, deploy = VERSION_ENVIRONMENT_KEYS
    checks = 0

    with tempfile.TemporaryDirectory(prefix="cpf-cmp-version-self-test-") as temporary:
        fixture = Path(temporary)
        script = fixture / "native" / VERSION_SCRIPT.name
        script.parent.mkdir()
        shutil.copyfile(VERSION_SCRIPT, script)
        properties = fixture / "gradle.properties"
        properties.write_text(f"{PUBLICATION_KEY}=1.12.2-fixture-one\n", encoding="utf-8")
        header = fixture / "generated headers" / "CpfCmpVersion.h"
        header.parent.mkdir()

        def check(
            name: str,
            values: dict[str, str],
            expected: str | None = None,
            error: str | None = None,
            script_path: Path = script,
            with_output: bool = True,
        ) -> None:
            nonlocal checks
            before = header.read_bytes() if header.exists() else None
            command = [cmake]
            if with_output:
                command.append(f"-DOUT={header}")
            command.extend(["-P", str(script_path)])
            try:
                result = subprocess.run(
                    command,
                    env={**environment, **values},
                    capture_output=True,
                    text=True,
                    timeout=30,
                    check=False,
                )
            except subprocess.TimeoutExpired as failure:
                raise GateError(f"vendor info self-test: {name}: CMake timed out") from failure
            diagnostics = result.stdout + result.stderr
            if error is not None:
                # CMake wraps diagnostics according to the terminal width.
                if result.returncode == 0 or error not in " ".join(diagnostics.split()):
                    raise GateError(
                        f"vendor info self-test: {name}: expected failure {error!r}; "
                        f"exit={result.returncode}\n{diagnostics}"
                    )
                if (header.read_bytes() if header.exists() else None) != before:
                    raise GateError(f"vendor info self-test: {name}: failure modified the header")
            else:
                expected_header = f'#define CPF_CMP_VERSION "{expected}"\n'
                if result.returncode != 0 or not header.exists():
                    raise GateError(
                        f"vendor info self-test: {name}: header generation failed; "
                        f"exit={result.returncode}\n{diagnostics}"
                    )
                if header.read_text(encoding="utf-8") != expected_header:
                    raise GateError(f"vendor info self-test: {name}: unexpected header contents")
            checks += 1

        check("publication fallback", {}, "1.12.2-fixture-one")
        check("custom priority", {custom: "custom", effective: "effective", deploy: "deploy"}, "custom")
        check("effective priority", {effective: "effective", deploy: "deploy"}, "effective")
        check("deploy override", {deploy: "deploy"}, "deploy")
        check("trim and skip blank overrides", {custom: " \t ", effective: " effective \t"}, "effective")
        check("all blank overrides", dict.fromkeys(VERSION_ENVIRONMENT_KEYS, " \t "), "1.12.2-fixture-one")

        # An old, explicit timestamp catches unconditional rewrites even on
        # filesystems whose timestamp resolution is too coarse for rapid calls.
        timestamp = 1_600_000_000_000_000_000
        os.utime(header, ns=(timestamp, timestamp))
        before_mtime = header.stat().st_mtime_ns
        check("unchanged version", {}, "1.12.2-fixture-one")
        if header.stat().st_mtime_ns != before_mtime:
            raise GateError("vendor info self-test: unchanged version rewrote the header")
        check("incremental environment change", {custom: "updated"}, "updated")

        for name, value in (
            ("quote", 'bad"version'),
            ("backslash", "bad\\version"),
            ("newline", "bad\nversion"),
            ("carriage return", "bad\rversion"),
        ):
            check(name, {custom: value}, error="cannot be embedded in a C string")
        check("missing output", {}, error="OUT is required", with_output=False)

        # Also exercise the script in the real checkout. Derive the expected
        # publication independently so ordinary release version bumps stay valid.
        publication_versions = [
            line.partition("=")[2].strip()
            for line in (ROOT_DIR / "gradle.properties").read_text(encoding="utf-8").splitlines()
            if line.partition("=")[0].strip() == PUBLICATION_KEY
        ]
        if len(publication_versions) != 1 or not publication_versions[0]:
            raise GateError("vendor info self-test: checkout has no unique Compose publication version")
        check("checkout publication", {}, publication_versions[0], script_path=VERSION_SCRIPT)

        properties.write_text(f"{PUBLICATION_KEY}=1.12.2-fixture-two\n", encoding="utf-8")
        check("incremental publication change", {}, "1.12.2-fixture-two")
        properties.write_text(f"{PUBLICATION_KEY}=\n", encoding="utf-8")
        check("empty publication", {}, error="cannot be embedded in a C string")
        properties.write_text("unrelated=value\n", encoding="utf-8")
        check("missing publication", {}, error=f"Expected one {PUBLICATION_KEY} setting")
        properties.write_text(f"{PUBLICATION_KEY}=one\n{PUBLICATION_KEY}=two\n", encoding="utf-8")
        check("duplicate publication", {}, error=f"Expected one {PUBLICATION_KEY} setting")
        properties.write_text(f'{PUBLICATION_KEY}=bad"version\n', encoding="utf-8")
        check("unsafe publication", {}, error="cannot be embedded in a C string")

    log(f"vendor info version self-test passed ({checks} checks)")


if __name__ == "__main__":
    try:
        run_vendor_info_self_test()
    except GateError as error:
        raise SystemExit(str(error))
