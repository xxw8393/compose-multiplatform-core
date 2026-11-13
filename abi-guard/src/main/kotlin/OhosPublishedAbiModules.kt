/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.jetbrains.androidx.abi

import java.io.File

/**
 * Catalog of published Compose / Navigation / Lifecycle modules that ship OHOS klib variants
 * (46 modules from the quality-guard requirements).
 */
object OhosPublishedAbiModules {
    const val EXPECTED_COUNT = 46
    const val BASELINE_ROOT = "abi-guard/baselines/published"
    const val ARTIFACTS_RELATIVE_PATH = "$BASELINE_ROOT/artifacts.txt"

    const val CHECK_TASK_NAME = "checkOhosPublishedAbi"
    const val UPDATE_TASK_NAME = "updateOhosPublishedAbi"
    const val DUMP_TASK_NAME = "dumpOhosPublishedAbi"
    const val FORK_TASK_NAME = "checkOhosPublishedFork"

    const val OHOS_ARM = "ohosArm64"
    const val OHOS_X64 = "ohosX64"

    const val SKIP_PROPERTY = "ohos.published.abi.skip"

    val modules: List<OhosPublishedAbiModule> =
        listOf(
            OhosPublishedAbiModule("adaptive", ":compose:material3:adaptive:adaptive"),
            OhosPublishedAbiModule("adaptive-layout", ":compose:material3:adaptive:adaptive-layout"),
            OhosPublishedAbiModule(
                "adaptive-navigation",
                ":compose:material3:adaptive:adaptive-navigation",
            ),
            OhosPublishedAbiModule("animation", ":compose:animation:animation"),
            OhosPublishedAbiModule("animation-core", ":compose:animation:animation-core"),
            OhosPublishedAbiModule("animation-graphics", ":compose:animation:animation-graphics"),
            OhosPublishedAbiModule("annotation", ":annotation:annotation"),
            OhosPublishedAbiModule("collection", ":collection:collection"),
            OhosPublishedAbiModule("export", ":compose:export:export"),
            OhosPublishedAbiModule("foundation", ":compose:foundation:foundation"),
            OhosPublishedAbiModule("foundation-layout", ":compose:foundation:foundation-layout"),
            OhosPublishedAbiModule("lifecycle-common", ":lifecycle:lifecycle-common"),
            OhosPublishedAbiModule("lifecycle-runtime", ":lifecycle:lifecycle-runtime"),
            OhosPublishedAbiModule(
                "lifecycle-runtime-compose",
                ":lifecycle:lifecycle-runtime-compose",
            ),
            OhosPublishedAbiModule("lifecycle-viewmodel", ":lifecycle:lifecycle-viewmodel"),
            OhosPublishedAbiModule(
                "lifecycle-viewmodel-compose",
                ":lifecycle:lifecycle-viewmodel-compose",
            ),
            OhosPublishedAbiModule(
                "lifecycle-viewmodel-navigation3",
                ":lifecycle:lifecycle-viewmodel-navigation3",
            ),
            OhosPublishedAbiModule(
                "lifecycle-viewmodel-savedstate",
                ":lifecycle:lifecycle-viewmodel-savedstate",
            ),
            OhosPublishedAbiModule("material", ":compose:material:material"),
            OhosPublishedAbiModule("material-navigation", ":compose:material:material-navigation"),
            OhosPublishedAbiModule("material-ripple", ":compose:material:material-ripple"),
            OhosPublishedAbiModule("material3", ":compose:material3:material3"),
            OhosPublishedAbiModule(
                "material3-adaptive-navigation-suite",
                ":compose:material3:material3-adaptive-navigation-suite",
            ),
            OhosPublishedAbiModule(
                "material3-window-size-class",
                ":compose:material3:material3-window-size-class",
            ),
            OhosPublishedAbiModule("navigation-common", ":navigation:navigation-common"),
            OhosPublishedAbiModule("navigation-compose", ":navigation:navigation-compose"),
            OhosPublishedAbiModule("navigation-runtime", ":navigation:navigation-runtime"),
            OhosPublishedAbiModule("navigation3-runtime", ":navigation3:navigation3-runtime"),
            OhosPublishedAbiModule("navigation3-ui", ":navigation3:navigation3-ui"),
            OhosPublishedAbiModule("navigationevent", ":navigationevent:navigationevent"),
            OhosPublishedAbiModule(
                "navigationevent-compose",
                ":navigationevent:navigationevent-compose",
            ),
            OhosPublishedAbiModule("runtime", ":compose:runtime:runtime"),
            OhosPublishedAbiModule("runtime-annotation", ":compose:runtime:runtime-annotation"),
            OhosPublishedAbiModule("runtime-saveable", ":compose:runtime:runtime-saveable"),
            OhosPublishedAbiModule("savedstate", ":savedstate:savedstate"),
            OhosPublishedAbiModule("savedstate-compose", ":savedstate:savedstate-compose"),
            OhosPublishedAbiModule("ui", ":compose:ui:ui"),
            OhosPublishedAbiModule("ui-adaptive", ":compose:ui:ui-adaptive"),
            OhosPublishedAbiModule("ui-arkui", ":compose:ui:ui-arkui"),
            OhosPublishedAbiModule("ui-backhandler", ":compose:ui:ui-backhandler"),
            OhosPublishedAbiModule("ui-geometry", ":compose:ui:ui-geometry"),
            OhosPublishedAbiModule("ui-graphics", ":compose:ui:ui-graphics"),
            OhosPublishedAbiModule("ui-text", ":compose:ui:ui-text"),
            OhosPublishedAbiModule("ui-unit", ":compose:ui:ui-unit"),
            OhosPublishedAbiModule("ui-util", ":compose:ui:ui-util"),
            OhosPublishedAbiModule("window-core", ":window:window-core"),
        )

    val projectPathToModule: Map<String, OhosPublishedAbiModule> =
        modules.associateBy { it.projectPath }

    init {
        require(modules.size == EXPECTED_COUNT) {
            "OHOS published ABI catalog must contain $EXPECTED_COUNT modules, found ${modules.size}"
        }
        val duplicatePaths =
            modules.groupingBy { it.projectPath }.eachCount().filter { it.value > 1 }
        require(duplicatePaths.isEmpty()) {
            "Duplicate OHOS published ABI gradle paths: $duplicatePaths"
        }
        val duplicateNames =
            modules.groupingBy { it.shortName }.eachCount().filter { it.value > 1 }
        require(duplicateNames.isEmpty()) {
            "Duplicate OHOS published ABI short names: $duplicateNames"
        }
    }

    fun baselineDirRelative(shortName: String): String = "$BASELINE_ROOT/$shortName"

    fun parseArtifactsTxt(text: String): List<OhosPublishedAbiModule> =
        text
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { line ->
                val parts = line.split('\t')
                require(parts.size == 2) { "Invalid artifacts.txt line: '$line'" }
                OhosPublishedAbiModule(parts[0], parts[1])
            }
            .toList()

    fun verifyArtifactsCatalog(rootDir: File) {
        val artifactsFile = File(rootDir, ARTIFACTS_RELATIVE_PATH)
        check(artifactsFile.isFile) {
            "[OHOS-PUBLISHED-ABI-CONFIG] Missing $ARTIFACTS_RELATIVE_PATH"
        }
        val listed = parseArtifactsTxt(artifactsFile.readText())
        check(listed == modules) {
            "[OHOS-PUBLISHED-ABI-CONFIG] $ARTIFACTS_RELATIVE_PATH drifted from " +
                "OhosPublishedAbiModules (${listed.size} vs ${modules.size})."
        }
    }

    fun projectName(projectPath: String): String = projectPath.substringAfterLast(':')
}

data class OhosPublishedAbiModule(val shortName: String, val projectPath: String)
