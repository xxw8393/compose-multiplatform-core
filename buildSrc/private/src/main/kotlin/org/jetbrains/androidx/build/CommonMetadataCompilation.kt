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

// region ohos
package org.jetbrains.androidx.build

import androidx.build.AndroidXMultiplatformExtension
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.Usage
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.InternalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinPluginLifecycle
import org.jetbrains.kotlin.gradle.plugin.launchInStage
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinCommonCompilation
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinMetadataTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinSharedNativeCompilation
import org.jetbrains.kotlin.gradle.plugin.mpp.isHostSpecificKonanTargetsSet
import org.jetbrains.kotlin.gradle.plugin.mpp.moduleNameForCompilation

/**
 * Publishes real Common metadata when redirects leave a cross-platform API with only Native builds.
 *
 * The KGP lifecycle hook runs after metadata creation, before consumers capture its outputs. It is
 * accessed through buildSrc's friend dependency and must be checked when upgrading KGP. The
 * existing source-set output collection remains the single input for inter-project dependencies,
 * IDE metadata locations, and allMetadataJar. Platform source compilations, redirect variants, and
 * publication coordinates are not changed.
 */
@OptIn(ExperimentalKotlinGradlePluginApi::class, InternalKotlinGradlePluginApi::class)
internal fun Project.configureCommonMetadataCompilation(
    kmp: KotlinMultiplatformExtension,
    multiplatform: AndroidXMultiplatformExtension,
) {
    launchInStage(KotlinPluginLifecycle.Stage.AfterFinaliseCompilations) {
        val metadata =
            kmp.targets.findByName("metadata") as? KotlinMetadataTarget ?: return@launchInStage
        val original =
            metadata.compilations.findByName("commonMain") as? KotlinSharedNativeCompilation
                ?: return@launchInStage
        val redirectedPlatformTypes =
            multiplatform.redirectTargetDecls
                .mapNotNull { kmp.targets.findByName(it.targetName)?.platformType }
                .toSet()
        if (
            redirectedPlatformTypes.none {
                it != KotlinPlatformType.native && it != KotlinPlatformType.common
            }
        )
            return@launchInStage
        check(!isHostSpecificKonanTargetsSet(original.konanTargets.toSet())) {
            "$path: cross-platform commonMain metadata must not be host-specific"
        }

        val compilerRuntime =
            configurations.create("commonMetadataCompilerRuntime") {
                it.isCanBeConsumed = false
                it.isCanBeResolved = true
                it.attributes.attribute(
                    Usage.USAGE_ATTRIBUTE,
                    objects.named(Usage::class.java, Usage.JAVA_RUNTIME),
                )
            }
        val catalog =
            rootProject.extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
        dependencies.add(
            compilerRuntime.name,
            catalog.findLibrary("kotlinCompilerEmbeddable").get(),
        )

        val sourceSet = original.defaultSourceSet
        val nativeTask = original.compileTaskProvider.get()
        val options = nativeTask.compilerOptions
        // The disabled legacy compilation still inherits all Common-specific compiler options.
        // Read those options without enabling the legacy task or adding another published fragment.
        val commonOptions =
            (metadata.compilations.getByName("main") as KotlinCommonCompilation)
                .compileTaskProvider
                .get()
                .compilerOptions
        val extraPluginData = nativeTask.kotlinPluginData?.orNull
        val logicalPlatforms =
            (redirectedPlatformTypes + KotlinPlatformType.native)
                .mapNotNull {
                    when (it) {
                        KotlinPlatformType.androidJvm,
                        KotlinPlatformType.jvm -> "JVM"
                        KotlinPlatformType.native -> "Native"
                        KotlinPlatformType.js -> "JS"
                        KotlinPlatformType.wasm -> "WasmJs"
                        else -> null
                    }
                }
                .distinct()
        val replacement =
            tasks.register("compileCommonMainMetadata", CompileCommonMetadataTask::class.java) {
                task ->
                task.description =
                    "Compiles cross-platform commonMain metadata without an auxiliary platform target."
                task.sources.from(sourceSet.allKotlinSources)
                task.compilerRuntime.from(compilerRuntime)
                task.metadataClasspath.from(original.compileDependencyFiles)
                task.compilerPluginClasspath.from(nativeTask.compilerPluginClasspath)
                task.compilerPluginClasspath.from(extraPluginData?.classpath ?: files())
                task.compilerPluginOptions.set(
                    nativeTask.compilerPluginOptions.arguments +
                        (extraPluginData?.options?.arguments ?: emptyList())
                )
                task.moduleName.set(original.moduleNameForCompilation())
                task.languageVersion.set(options.languageVersion.map { it.version })
                task.apiVersion.set(options.apiVersion.map { it.version })
                task.optIns.set(options.optIn)
                task.targetPlatforms.set(logicalPlatforms)
                task.freeCompilerArgs.set(
                    commonOptions.freeCompilerArgs.map { arguments ->
                        arguments +
                            buildList {
                                add("-Xmulti-platform")
                                if (commonOptions.progressiveMode.get()) add("-progressive")
                                if (commonOptions.allWarningsAsErrors.get()) add("-Werror")
                                if (commonOptions.suppressWarnings.get()) add("-nowarn")
                            }
                    }
                )
                task.outputDirectory.set(
                    layout.buildDirectory.dir("classes/kotlin/commonMetadata/${sourceSet.name}")
                )
            }

        original.output.classesDirs.setFrom(replacement.flatMap { it.outputDirectory })
        nativeTask.enabled = false
        tasks
            .matching { it.name == original.compileAllTaskName || it.name == "assemble" }
            .configureEach { it.dependsOn(replacement) }
    }
}
// endregion
