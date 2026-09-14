/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.test.launcher

/**
 * Developer-facing contract of every HAP test module currently wired into the OHOS
 * instrumented test pipeline.
 *
 * This catalog is intentionally **not** consumed by Gradle/shell at build time. It exists
 * so that the four places that must agree on the module id list stay auditable in one file:
 *
 * 1. `busytown/ohos/ohos_compose_tests.py` — `HAP_TEST_MODULES` whitelist (entry parser).
 * 2. `compose/integration-tests/ohos-test-hap/build_test_hap.sh` — `case` valid-id list.
 * 3. `compose/integration-tests/ohos-test-launcher/build.gradle` — `testModules.contains(...)`
 *    sourceDir / dependency / `registerAll()` blocks.
 * 4. This file — `OhosTestModuleCatalog.modules`.
 *
 * `busytown/ohos/ohos_compose_tests.py --self-test` asserts all four report the same id set.
 * When onboarding a new module, update **all four** in the same change; the self-test will
 * reject the PR if any drifts. See `README_MODULE_ONBOARDING.md` for the copy-paste template.
 *
 * Only modules whose Gradle sourceDir, shell `case`, and Python whitelist entries are already
 * wired belong here. Modules that only have an `ohos()` target but no
 * `ohosInstrumentedTest` wiring yet (for example `ui-util`, `runtime-saveable`,
 * `foundation`, `foundation-layout`) must NOT be added until their wiring lands — otherwise
 * `--modules <id>` would pass entry parsing and fail at build time with a misleading error.
 */
internal enum class OhosTestModuleKind {
    Computation,
    UiFoundation,
    RealRenderingVisual
}

internal data class OhosTestModuleDescriptor(
    val id: String,
    val gradlePath: String,
    val kind: OhosTestModuleKind,
    val sourceSetPath: String,
    val registerCall: String
)

internal object OhosTestModuleCatalog {
    val modules: List<OhosTestModuleDescriptor> = listOf(
        OhosTestModuleDescriptor(
            id = "ui",
            gradlePath = ":compose:ui:ui",
            kind = OhosTestModuleKind.UiFoundation,
            sourceSetPath = "../../ui/ui/src/ohosInstrumentedTest/kotlin",
            registerCall = "UiTestCases.registerAll()"
        ),
        OhosTestModuleDescriptor(
            id = "geometry",
            gradlePath = ":compose:ui:ui-geometry",
            kind = OhosTestModuleKind.Computation,
            sourceSetPath = "../../ui/ui-geometry/src/ohosInstrumentedTest/kotlin",
            registerCall = "GeometryTestCases.registerAll()"
        ),
        OhosTestModuleDescriptor(
            id = "unit",
            gradlePath = ":compose:ui:ui-unit",
            kind = OhosTestModuleKind.Computation,
            sourceSetPath = "../../ui/ui-unit/src/ohosInstrumentedTest/kotlin",
            registerCall = "UnitTestCases.registerAll()"
        ),
        OhosTestModuleDescriptor(
            id = "graphics",
            gradlePath = ":compose:ui:ui-graphics",
            kind = OhosTestModuleKind.Computation,
            sourceSetPath = "../../ui/ui-graphics/src/ohosInstrumentedTest/kotlin",
            registerCall = "GraphicsTestCases.registerAll()"
        ),
        OhosTestModuleDescriptor(
            id = "animation-core",
            gradlePath = ":compose:animation:animation-core",
            kind = OhosTestModuleKind.Computation,
            sourceSetPath = "../../animation/animation-core/src/ohosInstrumentedTest/kotlin",
            registerCall = "AnimationCoreTestCases.registerAll()"
        ),
        OhosTestModuleDescriptor(
            id = "runtime",
            gradlePath = ":compose:runtime:runtime",
            kind = OhosTestModuleKind.Computation,
            sourceSetPath = "../../runtime/runtime/src/ohosInstrumentedTest/kotlin",
            registerCall = "RuntimeTestCases.registerAll()"
        ),
        OhosTestModuleDescriptor(
            id = "material",
            gradlePath = ":compose:material:material",
            kind = OhosTestModuleKind.Computation,
            sourceSetPath = "../../material/material/src/ohosInstrumentedTest/kotlin",
            registerCall = "MaterialTestCases.registerAll()"
        )
    )

    val ids: Set<String> = modules.map { it.id }.toSet()
}
