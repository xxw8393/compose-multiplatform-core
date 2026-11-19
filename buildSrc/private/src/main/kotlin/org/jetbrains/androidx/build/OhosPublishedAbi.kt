/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.jetbrains.androidx.build

import groovy.lang.Closure
import java.io.File
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.execution.TaskExecutionGraph
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.SetProperty
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

private const val CATALOG_EXTRA = "ohosPublishedAbiCatalog"
private const val ARTIFACTS = "abi-guard/baselines/published/artifacts.txt"
private const val DUMP_TASK = "internalDumpKotlinAbi"

/**
 * OHOS plus the iOS targets created by `ios()` (`iosArm64`, `iosSimulatorArm64`).
 * Modules that do not declare `ios()` simply have no such dump inputs.
 */
private val PUBLISHED_ABI_TARGETS =
    setOf("ohosArm64", "ohosX64", "iosArm64", "iosSimulatorArm64")

private val ABI_ENTRY_TASKS = setOf(DUMP_TASK, "checkKotlinAbi", "updateKotlinAbi")

/**
 * KGP `abiValidation` for the published catalog in [ARTIFACTS].
 * Comparison, fork check, baseline copy and the summary live in `scripts/ohos_klib_abi.py`.
 * Dump inputs are ohosArm64, ohosX64, iosArm64 and iosSimulatorArm64 when the module
 * declares them. buildSrc is plain Kotlin, so Gradle `Action`
 * callbacks take an explicit parameter (there is no Kotlin-DSL receiver).
 * `scripts/ohos_klib_abi.py` strips the license header into
 * `build/ohos-published-abi/reference/<shortName>` before `checkKotlinAbi`.
 */
@OptIn(ExperimentalAbiValidation::class)
fun Project.configurePublishedOhosAbi(kmp: KotlinMultiplatformExtension) {
    val shortName = publishedAbiCatalog(rootProject)[path] ?: return
    if (providers.gradleProperty("ohos.published.abi.skip").orNull.toBoolean()) {
        return
    }
    kmp.abiValidation { extension ->
        val override = providers.gradleProperty("ohos.published.abi.referenceDir").orNull
        val prepared =
            rootProject.layout.buildDirectory.dir("ohos-published-abi/reference/$shortName")
        val reference =
            when {
                override != null -> rootProject.layout.projectDirectory.dir(override)
                prepared.get().asFile.isDirectory -> prepared.get()
                else ->
                    rootProject.layout.projectDirectory.dir(
                        "abi-guard/baselines/published/$shortName"
                    )
            }
        extension.referenceDumpDir.set(reference)
        extension.keepLocallyUnsupportedTargets.set(false)
        extension.filters { filters ->
            filters.exclude { exclude ->
                exclude.annotatedWith.addAll(OHOS_PUBLISHED_ABI_NON_PUBLIC_MARKERS)
            }
        }
    }
    gradle.projectsEvaluated {
        tasks.named(DUMP_TASK).configure { task ->
            restrictDumpToPublishedTargets(task)
        }
        dropNonPublishedDumpDependencies(this@configurePublishedOhosAbi, DUMP_TASK)
    }
}

private fun publishedAbiCatalog(root: Project): Map<String, String> {
    val extra = root.extensions.extraProperties
    if (extra.has(CATALOG_EXTRA)) {
        @Suppress("UNCHECKED_CAST")
        return extra.get(CATALOG_EXTRA) as Map<String, String>
    }
    val file = File(root.rootDir, ARTIFACTS)
    val catalog = linkedMapOf<String, String>()
    if (file.isFile) {
        file.readLines().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split('\t')
            if (parts.size == 2) {
                catalog[parts[1]] = parts[0]
            }
        }
    }
    extra.set(CATALOG_EXTRA, catalog)
    return catalog
}

private fun restrictDumpToPublishedTargets(task: Task) {
    @Suppress("UNCHECKED_CAST")
    val klib = task.property("klib") as ListProperty<Any>
    @Suppress("UNCHECKED_CAST")
    val jvm = task.property("jvm") as ListProperty<Any>
    @Suppress("UNCHECKED_CAST")
    val unsupported = task.property("unsupportedTargets") as SetProperty<Any>
    val published =
        klib.get().filter { info ->
            val targetName = info.javaClass.getMethod("getTargetName").invoke(info) as String
            targetName in PUBLISHED_ABI_TARGETS
        }
    klib.set(published)
    jvm.set(emptyList())
    unsupported.set(emptySet())
    klib.finalizeValue()
    jvm.finalizeValue()
    unsupported.finalizeValue()
}

private fun dropNonPublishedDumpDependencies(project: Project, dumpTaskName: String) {
    val closure =
        object : Closure<Unit>(project) {
            fun doCall(graph: TaskExecutionGraph) {
                val entryTasks = project.gradle.startParameter.taskNames
                if (entryTasks.isEmpty() || entryTasks.any { it.substringAfterLast(':') !in ABI_ENTRY_TASKS }) {
                    return
                }
                val dump = project.tasks.findByName(dumpTaskName) ?: return
                if (!graph.hasTask(dump)) return
                val requested = entryTasks.toSet()
                graph.getDependencies(dump).forEach { dependency ->
                    if (!isUnpublishedCompileDependency(dependency.name)) return@forEach
                    val requestedDirectly =
                        requested.any { request ->
                            request == dependency.path ||
                                request == dependency.name ||
                                request.endsWith(dependency.path) ||
                                request.endsWith(":${dependency.name}")
                        }
                    if (!requestedDirectly) {
                        dependency.enabled = false
                    }
                }
            }
        }
    project.gradle.taskGraph.whenReady(closure)
}

private fun isUnpublishedCompileDependency(name: String): Boolean {
    if (name.contains("Ohos") || name.contains("Ios") || name.startsWith("ios")) return false
    return name.contains("Android") || name.contains("android") ||
        name.contains("Jvm") || name.contains("jvm") || name.contains("Macos") ||
        name.contains("Js") || name.contains("Wasm") || name.contains("Linux") ||
        name.contains("Mingw") || name.contains("Tvos") || name.contains("Watchos")
}

private val OHOS_PUBLISHED_ABI_NON_PUBLIC_MARKERS =
    setOf(
        "androidx.annotation.Experimental",
        "androidx.compose.animation.ExperimentalAnimationApi",
        "androidx.compose.animation.ExperimentalSharedTransitionApi",
        "androidx.compose.animation.core.ExperimentalAnimatableApi",
        "androidx.compose.animation.core.ExperimentalAnimationSpecApi",
        "androidx.compose.animation.core.ExperimentalTransitionApi",
        "androidx.compose.animation.core.InternalAnimationApi",
        "androidx.compose.animation.graphics.ExperimentalAnimationGraphicsApi",
        "androidx.compose.foundation.gestures.ExperimentalTapGestureDetectorBehaviorApi",
        "androidx.compose.foundation.ExperimentalFoundationApi",
        "androidx.compose.foundation.InternalFoundationApi",
        "androidx.compose.foundation.layout.ExperimentalLayoutApi",
        "androidx.compose.material.ExperimentalMaterialApi",
        "androidx.compose.material3.ExperimentalMaterial3Api",
        "androidx.compose.material3.ExperimentalMaterial3ComponentOverrideApi",
        "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
        "androidx.compose.runtime.ExperimentalComposeApi",
        "androidx.compose.runtime.ExperimentalComposeRuntimeApi",
        "androidx.compose.runtime.InternalComposeApi",
        "androidx.compose.runtime.InternalComposeTracingApi",
        "androidx.compose.ui.ExperimentalComposeUiApi",
        "androidx.compose.ui.InternalComposeUiApi",
        "androidx.compose.ui.input.pointer.util.ExperimentalVelocityTrackerApi",
        "androidx.compose.ui.node.InternalCoreApi",
        "androidx.compose.ui.test.ExperimentalTestApi",
        "androidx.compose.ui.test.InternalTestApi",
        "androidx.compose.ui.text.ExperimentalTextApi",
        "androidx.compose.ui.text.InternalTextApi",
        "androidx.compose.ui.unit.ExperimentalUnitApi",
        "androidx.lifecycle.viewmodel.compose.SavedStateHandleSaveableApi",
        "androidx.window.core.ExperimentalWindowApi",
    )
