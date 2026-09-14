#!/usr/bin/env python3
# Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
# Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.

"""Kotlin/Native OHOS test tier selection used by local and formal CI gates.

This module is independent from the HAP ``--tier`` switch. The HAP gate and the KN gate
each carry their own tier/profile contract; setting ``--tier`` never changes the KN
module slice, and ``--kn-tier`` never changes the HAP module slice.

KN tiers describe module selection; pass status comes from the current gate report:

- ``smoke`` (== ``legacy``) preserves ``DEFAULT_KN_MODULES`` and is the formal
  CI module selection. Inclusion does not imply a successful device run.
- ``expanded``/``full`` add UI/animation candidates that may need a HAP or still
  have failing tests to fix; they are for development diagnosis only.

The KN ``full`` tier is derived lazily from the repository's existing
``:mpp:testOhosArm64`` aggregate (``mpp/build.gradle.kts``'s ``testOhosArm64Paths``).
Importing this module never reads ``mpp/build.gradle.kts``. No test-case count is
hardcoded here; the module set is the contract.
"""

from __future__ import annotations

import re
from typing import Callable, Iterable

from ohos_test_common import DEFAULT_KN_MODULES, ROOT_DIR


KN_TIER_CHOICES = ("legacy", "smoke", "expanded", "full")
KN_CI_PROFILES = ("developer", "presubmit", "protected", "release")


def _ordered_unique(modules: Iterable[str]) -> tuple[str, ...]:
    """Preserve first-seen order while dropping duplicates."""
    return tuple(dict.fromkeys(modules))


def parse_mpp_ohos_test_modules(text: str) -> tuple[str, ...]:
    """Read the existing ``:mpp:testOhosArm64`` module source of truth.

    Returns the module paths as slash-separated (e.g. ``compose/ui/ui``), in file order.
    Raises ``ValueError`` if the list is absent, empty, or contains duplicates.
    """
    match = re.search(
        r"val\s+testOhosArm64Paths\s*=\s*listOf\s*\((?P<body>.*?)^\s*\)",
        text,
        re.DOTALL | re.MULTILINE,
    )
    if not match:
        raise ValueError(
            "mpp/build.gradle.kts has no testOhosArm64Paths module list"
        )
    gradle_paths = re.findall(r'"(:[A-Za-z0-9_.:-]+)"', match.group("body"))
    modules = tuple(
        path.removeprefix(":").replace(":", "/")
        for path in gradle_paths
    )
    if not modules:
        raise ValueError("mpp testOhosArm64Paths module list is empty")
    duplicates = sorted({module for module in modules if modules.count(module) > 1})
    if duplicates:
        raise ValueError(
            "mpp testOhosArm64Paths contains duplicates: " + ", ".join(duplicates)
        )
    return modules


def current_mpp_ohos_test_modules() -> tuple[str, ...]:
    """Return the native candidates from the live ``:mpp:testOhosArm64`` module set.

    Only called on demand (lazy); module import never touches this path. HAP-only
    invocations, ``--help``, and the default ``legacy`` tier are unaffected by mpp
    aggregate format drift.
    """
    try:
        text = (ROOT_DIR / "mpp/build.gradle.kts").read_text(encoding="utf-8")
    except OSError as error:
        raise ValueError(
            f"Cannot read mpp/build.gradle.kts for KN full tier: {error}"
        ) from error
    # The aggregate includes the JVM-only JUnit4 adapter and skips it when no OHOS
    # test task exists. The native gate must likewise avoid requesting a nonexistent
    # linkDebugTestOhosArm64 task for this module.
    return tuple(
        module
        for module in parse_mpp_ohos_test_modules(text)
        if module != "compose/ui/ui-test-junit4"
    )


_LEGACY_KN_MODULES = tuple(DEFAULT_KN_MODULES)
# Keep the existing default scope, including runtime, runtime-retain and
# graphics-shapes. Execution results must be checked in the current gate report.
_SMOKE_KN_MODULES = _ordered_unique(tuple(_LEGACY_KN_MODULES))
_EXPANDED_KN_MODULES = _ordered_unique(
    (
        *_LEGACY_KN_MODULES,
        "compose/runtime/runtime",
        "compose/animation/animation-core",
        "compose/ui/ui-test",
        "compose/ui/ui",
        "compose/foundation/foundation",
    )
)

# Static tiers only — none of these read mpp at import time. ``full`` is resolved
# lazily by ``_resolve_full_kn_modules`` each time it is requested.
# expanded/full are developer exploration / compatibility-diagnostic slices whose
# UI/animation modules may need the HAP application environment; they are NOT a
# formal pass promise.
_STATIC_KN_TIER_MODULES: dict[str, tuple[str, ...]] = {
    "legacy": _LEGACY_KN_MODULES,
    "smoke": _SMOKE_KN_MODULES,
    "expanded": _EXPANDED_KN_MODULES,
}


def _resolve_full_kn_modules(
    mpp_loader: Callable[[], tuple[str, ...]] = current_mpp_ohos_test_modules,
) -> tuple[str, ...]:
    """Return the full tier: expanded set plus the live mpp aggregate.

    Injectable ``mpp_loader`` lets self-test verify the lazy/dynamic behavior without
    touching disk. No process-level cache: the CLI parses once per run, and a cache
    would let a self-test injected loader pollute subsequent calls. Each request reads
    on demand, which still satisfies the import/HAP-never-touches-mpp lazy contract.
    """
    return _ordered_unique(
        (
            *_EXPANDED_KN_MODULES,
            *mpp_loader(),
        )
    )


def kn_modules_for_tier(
    tier: str,
    mpp_loader: Callable[[], tuple[str, ...]] = current_mpp_ohos_test_modules,
) -> list[str]:
    """Return a copy so callers cannot mutate the tier definition.

    Only ``full`` triggers ``mpp_loader`` (lazy); the three static tiers never read mpp.
    """
    if tier == "full":
        return list(_resolve_full_kn_modules(mpp_loader))
    try:
        return list(_STATIC_KN_TIER_MODULES[tier])
    except KeyError as error:
        raise ValueError(
            f"Unknown KN tier {tier!r}; expected one of {', '.join(KN_TIER_CHOICES)}"
        ) from error


def parse_kn_modules(value: str | Iterable[str]) -> list[str]:
    """Normalize an explicit developer-only module selection.

    Raises ``ValueError`` with a message naming the offending parameter and value when:
    the list is empty, contains duplicates, or contains an illegal path (non-identifier
    segments, ``..`` traversal, or empty segments).
    """
    raw = value.split(",") if isinstance(value, str) else value
    modules = [module.strip() for module in raw if module and module.strip()]
    if not modules:
        raise ValueError("--kn-modules must select at least one module")
    duplicates = sorted({module for module in modules if modules.count(module) > 1})
    if duplicates:
        raise ValueError("--kn-modules contains duplicates: " + ", ".join(duplicates))
    invalid = sorted(
        module
        for module in modules
        if not re.fullmatch(
            r"[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*",
            module,
        )
        or ".." in module.split("/")
    )
    if invalid:
        raise ValueError("--kn-modules contains invalid paths: " + ", ".join(invalid))
    return modules


def verify_kn_tier_metadata(
    mpp_loader: Callable[[], tuple[str, ...]] = current_mpp_ohos_test_modules,
) -> None:
    """Reject empty, duplicate, invalid, non-monotonic, or stale tier metadata.

    Delegates to ``_verify_tier_metadata`` with the live tier mapping (``full`` resolved
    lazily via ``mpp_loader``). The *raw* mpp aggregate (``mpp_loader()``) is passed as
    ``mpp_modules`` — NOT the already-merged ``full`` set — so the drift check actually
    catches a full tier that silently drops an mpp aggregate module. Self-test can call
    ``_verify_tier_metadata`` directly with a synthetic mapping to exercise the
    monotonic-shrinking and missing-mpp failure branches.
    """
    raw_mpp = mpp_loader()
    full = _ordered_unique((*_EXPANDED_KN_MODULES, *raw_mpp))
    tier_modules: dict[str, tuple[str, ...]] = {
        **_STATIC_KN_TIER_MODULES,
        "full": full,
    }
    _verify_tier_metadata(tier_modules, raw_mpp)


def _verify_tier_metadata(
    tier_modules: dict[str, tuple[str, ...]],
    mpp_modules: tuple[str, ...] | None = None,
) -> None:
    """Pure tier-mapping validator; injectable for negative self-test.

    Checks (each failure names the offending tier/previous/current and the specifics):
      - the mapping keys match ``KN_TIER_CHOICES`` in order;
      - every tier parses cleanly under ``parse_kn_modules`` and is non-empty;
      - each tier is a superset of the previous one (monotonic inclusion, no shrink);
      - when ``mpp_modules`` is provided, ``full`` contains every mpp aggregate module.
    """
    if tuple(tier_modules) != KN_TIER_CHOICES:
        raise ValueError(
            "KN tier metadata order no longer matches KN_TIER_CHOICES: "
            f"expected={list(KN_TIER_CHOICES)} actual={list(tier_modules)}"
        )
    for tier, modules in tier_modules.items():
        parse_kn_modules(modules)
        if not modules:
            raise ValueError(f"KN tier {tier} is empty")
    for previous, current in zip(KN_TIER_CHOICES, KN_TIER_CHOICES[1:]):
        prev_set = set(tier_modules[previous])
        curr_set = set(tier_modules[current])
        missing = sorted(prev_set - curr_set)
        if missing:
            raise ValueError(
                f"KN tier {current} must include every {previous} module; "
                f"missing={missing}"
            )
    if mpp_modules is not None:
        missing_mpp_modules = sorted(
            set(mpp_modules).difference(tier_modules["full"])
        )
        if missing_mpp_modules:
            raise ValueError(
                "KN full tier is missing modules from mpp testOhosArm64Paths: "
                + ", ".join(missing_mpp_modules)
            )


def validate_kn_ci_profile(
    *,
    gate: str,
    profile: str,
    tier: str,
    mode: str,
    run_kn_native: bool,
) -> None:
    """Reject a formal KN profile that silently runs a link-only or out-of-contract slice.

    The formal KN contract is ``smoke`` (modules that link into a standalone test.kexe
    not needing the HAP application environment). UI/animation/input full coverage is
    owned by the independent HAP ``--tier full`` real-device gate.

    - ``presubmit`` requires ``--kn-tier smoke``.
    - ``protected``/``release`` require ``--kn-tier smoke`` PLUS ``--mode run`` and
      ``--run-kn-native``; a link-only success cannot masquerade as real device
      execution success.
    - ``--kn-ci-profile`` only applies when ``--gate`` includes ``kn``.
    """
    if gate not in {"kn", "all"}:
        if profile != "developer":
            raise ValueError(
                "--kn-ci-profile applies only when --gate includes kn"
            )
        return
    if profile == "presubmit" and tier != "smoke":
        raise ValueError("KN presubmit profile requires --kn-tier smoke")
    if profile in {"protected", "release"}:
        if tier != "smoke":
            raise ValueError(
                f"KN {profile} profile requires --kn-tier smoke "
                "(UI/animation/input full coverage is owned by the HAP --tier full real-device gate)"
            )
        if mode != "run" or not run_kn_native:
            raise ValueError(
                f"KN {profile} profile requires --mode run --run-kn-native; "
                "a link-only result is incomplete"
            )
