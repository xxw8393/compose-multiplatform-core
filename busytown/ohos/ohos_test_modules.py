#!/usr/bin/env python3
# Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""Module whitelist, tier presets, quarantine, four-source consistency, upstream computation anchors."""

from __future__ import annotations

import re
from pathlib import Path

from ohos_test_common import (
    BUILD_TEST_HAP_SH,
    LAUNCHER_BUILD_GRADLE,
    OHOS_TEST_MODULE_CATALOG_KT,
    ROOT_DIR,
    GateError,
    _read_text,
)

# Canonical HAP test module whitelist. Must stay in lockstep with:
#   - compose/integration-tests/ohos-test-hap/build_test_hap.sh (case valid-id list)
#   - compose/integration-tests/ohos-test-launcher/build.gradle (testModules.contains(...) blocks)
#   - compose/integration-tests/ohos-test-launcher/.../OhosTestModuleCatalog.kt (catalog ids)
# `--self-test` asserts all four report the same id set (excluding "all"). Onboard a new module
# by updating all four in the same change; see README_MODULE_ONBOARDING.md.
HAP_TEST_MODULES = [
    "all",
    "ui",
    "geometry",
    "unit",
    "graphics",
    "animation-core",
    "runtime",
    "material",
]
TIER_SMOKE_MODULES = ["ui", "runtime", "graphics"]
TIER_SMOKE_VISUAL_SUITE = "Compose"


def parse_hap_test_modules(test_modules: str) -> set[str]:
    modules = {module.strip() for module in test_modules.split(",") if module.strip()}
    unknown = sorted(modules.difference(HAP_TEST_MODULES))
    if unknown:
        valid = ",".join(HAP_TEST_MODULES)
        raise GateError(
            f"Invalid --modules value: {','.join(unknown)}. "
            f"Use one or more of {valid}. "
            "To onboard a new module, update compose/integration-tests/ohos-test-launcher/build.gradle "
            "and compose/integration-tests/ohos-test-hap/build_test_hap.sh."
        )
    if not modules:
        raise GateError(f"Invalid --modules value: empty. Use one or more of {','.join(HAP_TEST_MODULES)}.")
    if "all" in modules and len(modules) > 1:
        raise GateError("Invalid --modules value: all cannot be combined with other modules.")
    return modules


def should_run_hap_visual_gate(test_modules: str) -> bool:
    modules = parse_hap_test_modules(test_modules)
    return "all" in modules or "ui" in modules


# ---- Four-source module id consistency ----
# The HAP module id list is duplicated across Python, shell, Gradle, and the Kotlin
# catalog. `assert_module_sources_consistent` is called from --self-test to reject drift
# between any two of them. Each parser returns the id set EXCLUDING the synthetic "all".

def parse_shell_module_ids(text: str) -> set[str]:
    """Extract valid HAP module ids from build_test_hap.sh.

    Matches the `case` line that lists the real module ids, e.g.:
        ui|geometry|unit|graphics|animation-core|runtime|material) ;;
    The renderer-backend `case` line (fusion-renderer|skia) is excluded by anchoring on
    the known module id `ui`.
    """
    ids: set[str] = set()
    for line in text.splitlines():
        stripped = line.strip()
        if "ui|" not in stripped or not stripped.endswith(") ;;"):
            continue
        body = stripped[:-len(") ;;")].strip()
        for piece in body.split("|"):
            piece = piece.strip()
            if piece and piece != "all":
                ids.add(piece)
    return ids


def parse_gradle_module_ids(text: str) -> set[str]:
    """Extract module ids referenced by `testModules.contains("<id>")` in build.gradle."""
    return {
        match
        for match in re.findall(r'testModules\.contains\("([^"]+)"\)', text)
        if match and match != "all"
    }


def parse_catalog_module_ids(text: str) -> set[str]:
    """Extract module ids declared as `id = "<id>"` in OhosTestModuleCatalog.kt."""
    return set(re.findall(r'\bid\s*=\s*"([^"]+)"', text))


def parse_computation_test_names(text: str) -> set[str]:
    """Extract test ids declared through `ohosComputationTest("id", ...)`."""
    return set(re.findall(r'\bohosComputationTest\(\s*"([^"]+)"', text))


def assert_upstream_computation_cases_present() -> None:
    """Keep the first large-scale upstream-derived onboarding batch auditable."""
    expected = {
        "runtime.upstream_derived_state_cached",
        "runtime.upstream_derived_state_snapshot_isolated",
        "runtime.upstream_structural_equality_policy_merges",
        "runtime.upstream_never_equal_policy_conflicts",
        "collection.upstream_stateList_contains_iterator",
        "collection.upstream_stateList_index_bounds",
        "unit.upstream_dpOffset_lerp_takeOrElse_toString",
        "unit.upstream_dpSize_arithmetic_lerp_toString",
        "unit.upstream_intrect_edges_and_lerp",
        "unit.upstream_velocity_arithmetic",
    }
    roots = [
        ROOT_DIR / "compose/ui/ui/src/ohosInstrumentedTest/kotlin",
        ROOT_DIR / "compose/ui/ui-unit/src/ohosInstrumentedTest/kotlin",
        ROOT_DIR / "compose/runtime/runtime/src/ohosInstrumentedTest/kotlin",
    ]
    actual: set[str] = set()
    for root in roots:
        for path in root.rglob("*.kt"):
            actual.update(parse_computation_test_names(_read_text(path)))
    missing = expected - actual
    if missing:
        raise GateError(
            "self-test: upstream-derived computation cases missing: "
            f"{sorted(missing)}. Add them before marking the onboarding batch complete."
        )


def parse_visual_catalog_index(text: str) -> list[tuple[str, str]]:
    """Return an ordered list of (case_id, suite) from RenderingVisualTestCatalog.kt.

    The device reports `catalogTotal` and dispatches cases by index in the same order the
    Kotlin `cases` list declares them. Python mirrors that order so it can decide whether
    to run/skip a case by index *before* launching the ability — this keeps `catalogTotal`
    authoritative while letting `--visual-suite`/`--visual-case-filter`/`--quarantine-file`
    hard-skip cases. Quarantined cases must not be launched at all, otherwise a device-side
    `VISUAL_CASE_FAIL` would fail the gate before Python can soft-skip it.

    Validation is fail-loud: an empty catalog, an empty/blank id or suite, a duplicate
    case id, or an id/suite count mismatch all raise GateError. The regexes capture empty
    values too (``[^"]*``) so that two entries with blank fields are reported as blank
    fields rather than misclassified as an empty catalog.
    """
    # Capture empty values too so blank ids/suites are validated, not silently dropped.
    ids = re.findall(r'\bid\s*=\s*"([^"]*)"', text)
    suites = re.findall(r'\bsuite\s*=\s*"([^"]*)"', text)
    if len(ids) != len(suites):
        raise GateError(
            f"RenderingVisualTestCatalog.kt id/suite count mismatch: "
            f"ids={len(ids)} suites={len(suites)}"
        )
    if len(ids) == 0:
        raise GateError(
            "RenderingVisualTestCatalog.kt has no visual catalog entries (empty catalog)"
        )
    for i, (case_id, suite) in enumerate(zip(ids, suites)):
        if not case_id.strip():
            raise GateError(
                f"RenderingVisualTestCatalog.kt entry[{i}] has an empty/blank id: {case_id!r}"
            )
        if not suite.strip():
            raise GateError(
                f"RenderingVisualTestCatalog.kt entry[{i}] has an empty/blank suite "
                f"for id={case_id!r}: {suite!r}"
            )
    seen: set[str] = set()
    duplicates: list[str] = []
    for case_id in ids:
        if case_id in seen:
            if case_id not in duplicates:
                duplicates.append(case_id)
        else:
            seen.add(case_id)
    if duplicates:
        raise GateError(
            "RenderingVisualTestCatalog.kt has duplicate case ids: "
            + ", ".join(duplicates)
        )
    return list(zip(ids, suites))


def assert_module_sources_consistent() -> None:
    """Reject drift between the four places that list HAP test module ids."""
    expected = {m for m in HAP_TEST_MODULES if m != "all"}
    shell_ids = parse_shell_module_ids(_read_text(BUILD_TEST_HAP_SH))
    gradle_ids = parse_gradle_module_ids(_read_text(LAUNCHER_BUILD_GRADLE))
    catalog_ids = parse_catalog_module_ids(_read_text(OHOS_TEST_MODULE_CATALOG_KT))

    sources = {
        "python HAP_TEST_MODULES": expected,
        "build_test_hap.sh case": shell_ids,
        "build.gradle testModules.contains": gradle_ids,
        "OhosTestModuleCatalog.kt ids": catalog_ids,
    }
    for name, ids in sources.items():
        if ids != expected:
            missing = expected - ids
            extra = ids - expected
            raise GateError(
                f"module id source drift in {name}: "
                f"missing={sorted(missing)} extra={sorted(extra)} "
                f"expected={sorted(expected)} actual={sorted(ids)}. "
                "Update all four sources together; see README_MODULE_ONBOARDING.md."
            )


# ---- Quarantine ----

def read_quarantine_ids(path: str) -> set[str]:
    """Parse a quarantine markdown file into a set of visual case ids.

    Only lines of the exact form `- `case.id`` are recognized. Any line that looks like a
    quarantine entry but cannot be parsed raises GateError — quarantine is a safety
    mechanism, so silent skip-parsing is the wrong direction (a flaky case would run
    instead of being isolated). Free-form prose bullets that do not start with `` `- ``
    are ignored, so explanatory paragraphs and headers remain legal.
    """
    if not path:
        return set()
    ids: set[str] = set()
    line_number = 0
    for raw in _read_text(Path(path)).splitlines():
        line_number += 1
        line = raw.strip()
        if not line.startswith("- `"):
            continue
        match = re.match(r"^-\s*`([^`]+)`", line)
        if not match:
            raise GateError(
                f"Malformed quarantine entry at {path}:{line_number}: {raw!r}. "
                "Expected `- `case.id``. Fix the file or remove the line."
            )
        ids.add(match.group(1))
    return ids


def should_skip_visual_case(case_id: str, suite: str, args) -> bool:
    """Pure selection predicate for host-driven visual cases."""
    if args.visual_suite and suite != args.visual_suite:
        return True
    if args.visual_case_filter and args.visual_case_filter not in case_id:
        return True
    if case_id in args.quarantine_ids:
        return True
    return False


def apply_tier(args) -> None:
    """Map --tier onto --modules / --visual-suite / --visual-case-filter / quarantine semantics.

    smoke/expanded/full UNCONDITIONALLY override the four selection fields so a user's
    pre-filled suite/filter/ignore cannot shrink tier coverage. Only `custom` preserves
    the user's explicit modules/visual_suite/visual_case_filter/ignore_quarantine.
    `quarantine_file` is never cleared here: smoke/expanded still isolate by file, while
    `full` bypasses quarantine via ignore_quarantine=True.

    - smoke:     modules=ui,runtime,graphics, visual-suite=Compose, filter="", ignore=False.
    - expanded:  modules=all, visual-suite="", filter="", ignore=False (quarantine honored).
    - full:      modules=all, visual-suite="", filter="", ignore=True (quarantine bypassed).
    - custom:    whatever the user passed is preserved verbatim.
    """
    tier = args.tier
    if tier == "custom":
        return
    if tier == "smoke":
        args.modules = ",".join(TIER_SMOKE_MODULES)
        args.visual_suite = TIER_SMOKE_VISUAL_SUITE
        args.visual_case_filter = ""
        args.ignore_quarantine = False
        return
    if tier in ("expanded", "full"):
        args.modules = "all"
        args.visual_suite = ""
        args.visual_case_filter = ""
        args.ignore_quarantine = tier == "full"
        return
