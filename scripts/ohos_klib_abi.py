#!/usr/bin/env python3
#
# Copyright (c) 2026 Huawei Device Co., Ltd.
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

"""Published OHOS klib ABI gate (KGP abiValidation). Invoked through scripts/ohos-klib-abi.sh.

abiValidation for the catalog in abi-guard/baselines/published/artifacts.txt is enabled by the
JetBrains AndroidX plugin. Gradle produces the dumps and runs checkKotlinAbi; this file validates
the catalog against settings.gradle (same drift rule as compose_multiplatform), rejects
ohosArm64/ohosX64 forks, copies baselines and prints the summary.
Dump inputs are ohosArm64, ohosX64 and, when the module declares ios(), iosArm64 and
iosSimulatorArm64. Modules such as ui-arkui stay OHOS-only. License headers live on the committed
baselines; checkKotlinAbi compares a stripped copy. Every file under build/kotlin/abi/ is part of
the baseline.
Exit codes: 0 match, 1 ABI diff or ohosArm64/ohosX64 fork / catalog drift, 2 missing dump or baseline.
"""

import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ROOT_NAME = "compose-multiplatform-core"
BASELINE_ROOT = "abi-guard/baselines/published"
ARTIFACTS = BASELINE_ROOT + "/artifacts.txt"
SETTINGS = "settings.gradle"
OHOS_ARM = "ohosArm64"
OHOS_X64 = "ohosX64"

TARGETS_LINE = re.compile(r"// Targets:\s*\[([^\]]*)]")
ALIAS_LINE = re.compile(r"// Alias:\s*(\S+)\s*=>\s*\[([^]]*)]")
INCLUDE_PROJECT_LINE = re.compile(r'includeProject\(\s*"([^"]+)"')
JETBRAINS_ANDROIDX_PLUGIN = re.compile(r"""id\(['"]JetBrainsAndroidXPlugin['"]\)""")
# Groovy/Kotlin DSL: ohosArm64() or ohosArm64 { ... }
OHOS_TARGET_DECLARATION = re.compile(r"\b(ohos|ohosArm64|ohosX64)\s*[({]")
OHOS_ARM_DECLARATION = re.compile(r"\bohosArm64\s*[({]")
OHOS_X64_DECLARATION = re.compile(r"\bohosX64\s*[({]")
OHOS_BOTH_DECLARATION = re.compile(r"\bohos\s*[({]")
CHECK_FAILED = re.compile(r"> Task (:[\w:-]*):checkKotlinAbi FAILED")
# Declares OHOS + JetBrainsAndroidXPlugin but is outside the published 46-module gate for now.
ABI_CATALOG_EXCLUSIONS = frozenset(
    {
        ":compose:material3:adaptive:adaptive-navigation3",
        ":compose:runtime:runtime-retain",
        ":compose:ui:ui-tooling-preview",
        ":graphics:graphics-shapes",
    }
)
LICENSE_MARKER = "// Copyright (c) 2026 Huawei Device Co., Ltd."
LICENSE_HEADER = """// Copyright (c) 2026 Huawei Device Co., Ltd.
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.
//
"""


def out_root():
    base = Path(os.environ["OUT_DIR"]) if os.environ.get("OUT_DIR") else ROOT / "out"
    return base / ROOT_NAME


OUT_DIR = out_root() / "build" / "ohos-published-abi"


class Module:
    def __init__(self, short_name, project_path):
        self.short_name = short_name
        self.project_path = project_path
        self.name = project_path.rsplit(":", 1)[-1]
        relative = project_path.lstrip(":").replace(":", "/")
        self.project_dir = ROOT / relative
        self.dump = out_root() / relative / "build/kotlin/abi" / (self.name + ".klib.api")
        self.baseline = "%s/%s/%s.klib.api" % (BASELINE_ROOT, short_name, self.name)
        script = ""
        for name in ("build.gradle", "build.gradle.kts"):
            build = self.project_dir / name
            if build.is_file():
                script = build.read_text(encoding="utf-8")
                break
        self.requires_both = bool(
            OHOS_BOTH_DECLARATION.search(script)
            or (OHOS_ARM_DECLARATION.search(script) and OHOS_X64_DECLARATION.search(script))
        )
        self.declares_ohos = self.requires_both or bool(
            OHOS_ARM_DECLARATION.search(script) or OHOS_X64_DECLARATION.search(script)
        )


def fail(message, code):
    print(message, file=sys.stderr)
    sys.exit(code)


def module_short_name(project_path):
    """Baseline directory name: last Gradle path segment (matches existing published dirs)."""
    return project_path.rsplit(":", 1)[-1]


def read_catalog():
    path = ROOT / ARTIFACTS
    if not path.is_file():
        fail("[OHOS-PUBLISHED-ABI-CONFIG] Missing " + ARTIFACTS, 1)
    modules = []
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != 2 or not parts[0] or not parts[1]:
            fail("Invalid artifacts.txt line: '%s'" % line, 1)
        modules.append(Module(parts[0], parts[1]))
    return modules


def included_projects(settings_text):
    projects = []
    for line in settings_text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("//"):
            continue
        match = INCLUDE_PROJECT_LINE.search(stripped)
        if match:
            projects.append(match.group(1))
    return projects


def read_project_build_script(project_path):
    relative = project_path.lstrip(":").replace(":", "/")
    for name in ("build.gradle.kts", "build.gradle"):
        build = ROOT / relative / name
        if build.is_file():
            return build.read_text(encoding="utf-8")
    return ""


def is_catalog_candidate(project_path, script):
    """OHOS includes that belong in the published ABI gate (settings-derived expected set)."""
    low = project_path.lower()
    if "demo" in low or "integration-tests" in low:
        return False
    name = project_path.rsplit(":", 1)[-1].lower()
    if name.endswith("-testing") or name.endswith("-test-utils") or name == "ui-test":
        return False
    if project_path in ABI_CATALOG_EXCLUSIONS:
        return False
    # JetBrainsAndroidXImplPlugin registers abiValidation; AndroidXPlugin alone is not enough
    # (e.g. :kruth:kruth declares OHOS but has no internalDumpKotlinAbi).
    if not JETBRAINS_ANDROIDX_PLUGIN.search(script):
        return False
    return bool(OHOS_TARGET_DECLARATION.search(script))


def expected_catalog():
    """settings.gradle includeProject order: JetBrains AndroidX modules that declare OHOS."""
    expected = []
    settings = ROOT / SETTINGS
    text = settings.read_text(encoding="utf-8") if settings.is_file() else ""
    for path in included_projects(text):
        script = read_project_build_script(path)
        if is_catalog_candidate(path, script):
            expected.append((module_short_name(path), path))
    return expected


def load_modules():
    """Drift rule like compose_multiplatform: artifacts.txt membership must match expected_catalog().

    Order in artifacts.txt is preserved as authored; only the set of modules is compared.
    """
    modules = read_catalog()
    if not modules:
        fail("[OHOS-PUBLISHED-ABI-CONFIG] %s lists no modules" % ARTIFACTS, 1)
    expected = expected_catalog()
    catalog_pairs = [(module.short_name, module.project_path) for module in modules]
    if set(catalog_pairs) != set(expected) or len(catalog_pairs) != len(expected):
        fail(
            "[OHOS-PUBLISHED-ABI-CONFIG] %s drifted from %s OHOS modules (%d vs %d)."
            % (ARTIFACTS, SETTINGS, len(modules), len(expected)),
            1,
        )
    return modules


def prepend_license(path):
    if not path.is_file():
        return
    text = path.read_text(encoding="utf-8")
    if text.startswith(LICENSE_MARKER):
        return
    path.write_text(LICENSE_HEADER + text, encoding="utf-8")


def strip_license(text):
    if text.startswith(LICENSE_HEADER):
        return text[len(LICENSE_HEADER):]
    if text.startswith(LICENSE_MARKER):
        lines = text.splitlines(keepends=True)
        index = 0
        while index < len(lines) and lines[index].startswith("//"):
            index += 1
            if lines[index - 1].strip() == "//":
                break
        return "".join(lines[index:])
    return text


def prepare_reference(module):
    """checkKotlinAbi diffs the raw dump. Stage baselines without the license header."""
    source = (ROOT / module.baseline).parent
    dest = OUT_DIR / "reference" / module.short_name
    if dest.exists():
        shutil.rmtree(dest)
    dest.mkdir(parents=True)
    if source.is_dir():
        for baseline in source.iterdir():
            if baseline.is_file():
                (dest / baseline.name).write_text(
                    strip_license(baseline.read_text(encoding="utf-8")),
                    encoding="utf-8",
                )


def prepend_license_in(directory):
    if not directory.is_dir():
        return
    for dump in directory.iterdir():
        if dump.is_file():
            prepend_license(dump)


def gradle_arguments(action):
    # Match the previous gate: this AndroidX monorepo needs full project evaluation so the
    # dump-task OHOS/iOS filter and dependency dropping are applied before the graph is used.
    args = ["--no-configuration-cache", "--no-configure-on-demand"]
    if action == "check":
        args.append("--continue")
    return args


def run_gradle(tasks, action, user_args):
    """Runs Gradle, streaming output. Returns (exit code, checkKotlinAbi project paths that FAILED)."""
    command = ["./gradlew"] + tasks + gradle_arguments(action) + user_args
    failed = set()
    proc = subprocess.Popen(
        command,
        cwd=str(ROOT),
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        bufsize=1,
    )
    assert proc.stdout is not None
    for line in proc.stdout:
        sys.stdout.write(line)
        match = CHECK_FAILED.search(line)
        if match:
            failed.add(match.group(1))
    code = proc.wait()
    sys.stdout.flush()
    return code, failed


def detect_fork(dump):
    """Returns (header targets, header misses an OHOS target, forked declarations)."""
    lines = dump.read_text(encoding="utf-8").splitlines()
    header = None
    for line in lines:
        match = TARGETS_LINE.fullmatch(line.strip())
        if match:
            header = match.group(1)
            break
    header_targets = [name.strip() for name in header.split(",") if name.strip()] if header is not None else []
    if OHOS_ARM not in header_targets or OHOS_X64 not in header_targets:
        return header_targets, True, []

    aliases = {}
    for line in lines:
        match = ALIAS_LINE.fullmatch(line.strip())
        if match:
            aliases[match.group(1)] = [name.strip() for name in match.group(2).split(",")]
    forks = []
    for index, line in enumerate(lines):
        if line.strip().startswith("// Alias:"):
            continue
        match = TARGETS_LINE.fullmatch(line.strip())
        if not match:
            continue
        targets = []
        for name in match.group(1).split(","):
            for target in aliases.get(name.strip(), [name.strip()]):
                if target not in targets:
                    targets.append(target)
        if (OHOS_ARM in targets) != (OHOS_X64 in targets):
            declaration = next(
                (rest.strip() for rest in lines[index + 1:] if rest.strip() and not rest.lstrip().startswith("//")),
                "",
            )
            forks.append("%s  targets=[%s]" % (declaration, ", ".join(targets)))
    return header_targets, False, forks


def diverge(modules):
    """Returns True when a module that declares both OHOS targets has a divergent public ABI."""
    failed = False
    for module in modules:
        if not module.requires_both:
            continue
        if not module.dump.is_file():
            print("[OHOS-PUBLISHED-ABI-CONFIG] Missing klib ABI dump for %s: %s. Compile ohosArm64/ohosX64 then rerun."
                  % (module.project_path, module.dump), file=sys.stderr)
            failed = True
            continue
        header_targets, header_misses, forks = detect_fork(module.dump)
        if header_misses:
            print("[OHOS-PUBLISHED-ABI-CONFIG] %s dump does not list both %s and %s.\nDump: %s\nHeader: [%s]"
                  % (module.project_path, OHOS_ARM, OHOS_X64, module.dump, ", ".join(header_targets)), file=sys.stderr)
            failed = True
        elif forks:
            print("[OHOS-PUBLISHED-ABI-BREAK] %s ohosArm64 / ohosX64 public ABI forked (%d declaration group(s))."
                  % (module.project_path, len(forks)), file=sys.stderr)
            for fork in forks[:20]:
                print("  - " + fork, file=sys.stderr)
            failed = True
    return failed


def summarize(modules, abi_matches):
    """check: the verdict per module comes from KGP checkKotlinAbi; prints the banner and writes the report."""
    matched = diffs = missing = 0
    log_lines, fork_lines, report_rows = [], [], []
    for module in modules:
        dump_exists = module.dump.is_file()
        missing_baselines = [] if (ROOT / module.baseline).is_file() else [module.baseline]
        if dump_exists:
            baseline_dir = (ROOT / module.baseline).parent
            for other in sorted(module.dump.parent.iterdir()):
                if other.is_file() and other.name != module.dump.name and not (baseline_dir / other.name).is_file():
                    missing_baselines.append("%s/%s/%s" % (BASELINE_ROOT, module.short_name, other.name))
        if not dump_exists or missing_baselines:
            details = []
            if not dump_exists:
                details.append("current dump missing: %s" % module.dump)
            details += ["baseline missing: " + path for path in missing_baselines]
            detail = "; ".join(details)
            missing += 1
            log_lines.append("MISSING  %s  %s" % (module.short_name, detail))
            report_rows.append("MISSING  %s  %s  %s" % (module.short_name, module.baseline, detail))
            continue
        header_targets, header_misses, forks = detect_fork(module.dump)
        targets_text = ", ".join(header_targets)
        if module.requires_both and header_misses:
            detail = "dump is missing a configured OHOS architecture: [%s]" % targets_text
            missing += 1
            log_lines.append("MISSING  %s  %s" % (module.short_name, detail))
            report_rows.append("MISSING  %s  %s  %s" % (module.short_name, module.baseline, detail))
            continue
        arch_note = "single-target(%s)" % targets_text if header_misses else "consistent"
        if abi_matches[module.project_path]:
            matched += 1
            log_lines.append("OK    %s  %s  arm64/x64=%s" % (module.short_name, module.baseline, arch_note))
            report_rows.append("MATCH  %s  %s" % (module.short_name, module.baseline))
        else:
            diffs += 1
            log_lines.append("DIFF  %s  %s" % (module.short_name, module.baseline))
            report_rows.append("DIFF  %s  %s" % (module.short_name, module.baseline))
        for fork in forks:
            fork_lines.append("FORK  %s  %s" % (module.short_name, fork))
            report_rows.append("FORK  %s  %s" % (module.short_name, fork))

    forks_count = len(fork_lines)
    if missing:
        exit_code, status = 2, "ENV"
    elif diffs or forks_count:
        exit_code, status = 1, "FAILED"
    else:
        exit_code, status = 0, "OK"

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    report = OUT_DIR / "check-report.txt"
    title = "OHOS PUBLISHED ABI CHECK"
    totals = "modules=%d  matched=%d  diffs=%d  forks=%d  missing=%d" % (
        len(modules), matched, diffs, forks_count, missing)
    head = [title, totals, "result=" + status, "exit=%d" % exit_code, "report=%s" % report]
    report.write_text("\n".join(head + [""] + report_rows) + "\n", encoding="utf-8")
    (OUT_DIR / "exit-code").write_text("%d\n" % exit_code, encoding="utf-8")

    for line in log_lines + fork_lines:
        print(line)
    rule = "=" * max(28, len(title), len(totals))
    print("\n".join([rule] + head + [rule, "OHOS_PUBLISHED_ABI_EXIT=%d" % exit_code, ""]))
    sys.stdout.flush()
    if exit_code:
        print("OHOS published ABI check %s (exit=%d). See %s" % (status, exit_code, report), file=sys.stderr)
    return exit_code


def main(argv):
    prog = os.environ.get("OHOS_KLIB_ABI_PROG", sys.argv[0])
    action = argv[0] if argv else "check"
    user_args = argv[1:]
    if action not in ("dump", "check", "update"):
        fail("Usage: %s {dump|check|update}" % prog, 2)

    modules = load_modules()
    exit_file = OUT_DIR / "exit-code"
    if action == "check" and exit_file.exists():
        exit_file.unlink()

    if action == "check":
        for module in modules:
            prepare_reference(module)
        # One Gradle invocation. Each module reads build/ohos-published-abi/reference/<shortName>.
        code, failed = run_gradle([m.project_path + ":checkKotlinAbi" for m in modules], action, user_args)
        for module in modules:
            prepend_license_in(module.dump.parent)
        if code != 0 and not failed:
            return code
        abi_matches = {m.project_path: m.project_path not in failed for m in modules}
        diverge(modules)
        return summarize(modules, abi_matches)

    code, _ = run_gradle([m.project_path + ":internalDumpKotlinAbi" for m in modules], action, user_args)
    if code != 0:
        return code
    for module in modules:
        prepend_license_in(module.dump.parent)
    if action == "dump":
        return 0

    if diverge(modules):
        return 1
    for module in modules:
        baseline_dir = (ROOT / module.baseline).parent
        baseline_dir.mkdir(parents=True, exist_ok=True)
        for dump in sorted(module.dump.parent.iterdir()):
            if dump.is_file():
                dest = baseline_dir / dump.name
                shutil.copyfile(str(dump), str(dest))
                prepend_license(dest)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
