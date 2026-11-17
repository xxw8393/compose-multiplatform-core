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

package org.jetbrains.androidx.abi

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.*
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

class OhosPublishedAbiPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        require(this == rootProject) { "Apply the published ABI convention to the root project only" }
        tasks.register("verifyOhosPublishedAbiCatalog") {
            doLast { OhosPublishedAbiModules.verifyArtifactsCatalog(rootDir) }
        }
        subprojects {
            plugins.withId("org.jetbrains.kotlin.multiplatform") {
                configureOhosPublishedAbiValidation(
                    extensions.getByType(KotlinMultiplatformExtension::class.java)
                )
            }
        }

        val moduleTaskPaths = { taskName: String ->
            OhosPublishedAbiModules.modules.map { "${it.projectPath}:$taskName" }
        }

        tasks.register(OhosPublishedAbiModules.DUMP_TASK_NAME) {
            group = "verification"
            description =
                "Dump OHOS published ABI snapshots for the ${OhosPublishedAbiModules.EXPECTED_COUNT} " +
                    "modules (KGP abiValidation)."
            dependsOn(moduleTaskPaths(OhosPublishedAbiModules.DUMP_TASK_NAME))
            doFirst { OhosPublishedAbiModules.verifyArtifactsCatalog(rootDir) }
        }

        val ohosPublishedAbiSummary = tasks.register<OhosPublishedAbiSummaryTask>("ohosPublishedAbiSummary") {
            group = "verification"
            description = "Print OHOS published ABI check totals: baseline diffs, arm64/x64 forks, exit code."
            dependsOn(moduleTaskPaths(OhosPublishedAbiModules.DUMP_TASK_NAME))
            mustRunAfter(moduleTaskPaths(OhosPublishedAbiModules.CHECK_TASK_NAME))
        }

        tasks.register(OhosPublishedAbiModules.CHECK_TASK_NAME) {
            group = "verification"
            description =
                "OHOS published ABI gate: baseline diff + ohosArm64/ohosX64 fork check for " +
                    "${OhosPublishedAbiModules.EXPECTED_COUNT} modules."
            dependsOn(ohosPublishedAbiSummary)
            dependsOn(moduleTaskPaths(OhosPublishedAbiModules.CHECK_TASK_NAME))
            doFirst { OhosPublishedAbiModules.verifyArtifactsCatalog(rootDir) }
        }

        tasks.register(OhosPublishedAbiModules.UPDATE_TASK_NAME) {
            group = "verification"
            description = "Refresh OHOS published ABI baselines under abi-guard/baselines/published/ after review."
            dependsOn(moduleTaskPaths(OhosPublishedAbiModules.UPDATE_TASK_NAME))
            doFirst { OhosPublishedAbiModules.verifyArtifactsCatalog(rootDir) }
        }
    }
}

/**
 * Enable KGP `abiValidation {}` for published libraries that ship an OHOS klib.
 * Baselines live under `abi-guard/baselines/published/<shortName>/`. The dump task is then restricted
 * to ohosArm64 / ohosX64 so JVM, iOS, and other targets are not compiled for this gate.
 * When a module enables both OHOS targets, the gate also fails if their public surfaces fork.
 */
@OptIn(ExperimentalAbiValidation::class)
fun Project.configureOhosPublishedAbiValidation(kmp: KotlinMultiplatformExtension) {
    val kgpDumpTask = "internalDumpKotlinAbi"
    val kgpCheckTask = "checkKotlinAbi"
    val kgpUpdateTask = "updateKotlinAbi"
    val abiGroup = "abi"

    val module = OhosPublishedAbiModules.projectPathToModule[path] ?: return
    if (providers.gradleProperty(OhosPublishedAbiModules.SKIP_PROPERTY).orNull.toBoolean()) {
        logger.lifecycle(
            "OHOS published ABI gate skipped for {} because -P{}=true",
            path,
            OhosPublishedAbiModules.SKIP_PROPERTY,
        )
        return
    }

    val baselineDir =
        rootProject.layout.projectDirectory.dir(
            OhosPublishedAbiModules.baselineDirRelative(module.shortName)
        )

    kmp.abiValidation {
        referenceDumpDir.set(baselineDir)
        keepLocallyUnsupportedTargets.set(false)
        filters {
            exclude {
                annotatedWith.addAll(OHOS_PUBLISHED_ABI_NON_PUBLIC_MARKERS)
            }
        }
    }

    val dumpTask = tasks.named(kgpDumpTask)
    dumpTask.configure {
        dependsOn(rootProject.tasks.named("verifyOhosPublishedAbiCatalog"))
        doLast {
            val dump = layout.buildDirectory.file("kotlin/abi/${project.name}.klib.api").get().asFile
            prependKlibApiLicenseHeaderIfAbsent(dump)
        }
    }
    val kgpCheck = tasks.named(kgpCheckTask)
    val kgpUpdate = tasks.named(kgpUpdateTask)

    val forkCheck = tasks.register<CheckOhosPublishedForkTask>(OhosPublishedAbiModules.FORK_TASK_NAME) {
        group = abiGroup
        description = "Fail when the klib dump's ohosArm64 / ohosX64 public ABI surfaces fork."
        dumpFile.set(layout.buildDirectory.file("kotlin/abi/${project.name}.klib.api"))
        modulePath.set(project.path)
        requireOhosTargets.set(false)
        dependsOn(dumpTask)
    }

    // Baselines must not be written before the architecture fork check succeeds.
    kgpUpdate.configure { dependsOn(forkCheck) }

    // KGP adds every target at ReadyForExecution. Register the restriction after that so the
    // dump task's inputs, and therefore its compile dependencies, are OHOS-only.
    gradle.projectsEvaluated {
        tasks.named(kgpDumpTask).configure {
            restrictDumpToOhosTargets(this)
        }
        dropNonOhosDumpDependencies(this@configureOhosPublishedAbiValidation, kgpDumpTask)
        val bothOhosTargets =
            kmp.targets.names.contains(OhosPublishedAbiModules.OHOS_ARM) &&
                kmp.targets.names.contains(OhosPublishedAbiModules.OHOS_X64)
        forkCheck.configure {
            requireOhosTargets.set(bothOhosTargets)
        }
    }

    tasks.register(OhosPublishedAbiModules.DUMP_TASK_NAME) {
        group = abiGroup
        description = "Dump OHOS published ABI snapshots (KGP abiValidation + OHOS fork check inputs)."
        dependsOn(dumpTask)
    }
    tasks.register(OhosPublishedAbiModules.CHECK_TASK_NAME) {
        group = abiGroup
        description =
            "OHOS published ABI gate: diff against abi-guard/baselines/published and reject " +
                "ohosArm64/ohosX64 forks."
        dependsOn(kgpCheck, forkCheck)
    }
    tasks.register(OhosPublishedAbiModules.UPDATE_TASK_NAME) {
        group = abiGroup
        description = "Refresh OHOS published ABI baselines after a reviewed breaking change."
        dependsOn(kgpUpdate, forkCheck)
    }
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
