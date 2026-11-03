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

package org.jetbrains.androidx.build

import androidx.build.KLOG_LEVEL
import androidx.build.OHOS_LTPO_DIAGNOSTICS
import androidx.build.OHOS_TRACE_ENABLED
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/** Generates the small compile-time switches consumed by the migrated OHOS implementations. */
internal fun Project.configureOhosBuildConfig(kmp: KotlinMultiplatformExtension) {
    when (path) {
        ":compose:ui:ui-graphics" -> configureOhosLogging(kmp)
        ":compose:ui:ui-util" -> configureOhosTracing(kmp)
        ":compose:ui:ui" -> {
            configureOhosRenderer(kmp)
            configureOhosLtpoDiagnostics(kmp)
        }
        ":compose:ui:ui-arkui" -> configureOhosLtpoArkTsDiagnostics()
    }
}

//region ohos
internal enum class OhosRendererBackendMode(val propertyValue: String, val backends: List<String>) {
    BOTH("both", listOf("fusion-renderer", "skia")),
    FUSION_RENDERER("fusion-renderer", listOf("fusion-renderer")),
    SKIA("skia", listOf("skia"));

    companion object {
        fun from(project: Project): OhosRendererBackendMode {
            val configuredValue =
                project.providers
                    .gradleProperty("compose.ohos.rendererbackend")
                    .getOrElse(BOTH.propertyValue)
                    .trim()
                    .lowercase()
            return entries.firstOrNull { it.propertyValue == configuredValue }
                ?: throw GradleException(
                    "Invalid compose.ohos.rendererbackend=$configuredValue. " +
                        "Allowed values: ${entries.joinToString { it.propertyValue }}."
                )
        }
    }
}

private fun Project.configureOhosRenderer(kmp: KotlinMultiplatformExtension) {
    val mode = OhosRendererBackendMode.from(this)
    val targetNames = setOf("ohosArm64", "ohosX64")
    val metadata =
        "supported=${mode.backends.joinToString(",")}\n" +
            "default=${mode.backends.first()}\n" +
            "mode=${mode.propertyValue}\n"

    // Match skiko: @ExternalSymbolName → kotlin.native.SymbolName (error without opt-in).
    kmp.sourceSets.configureEach { sourceSet ->
        if (sourceSet.name.startsWith("ohos", ignoreCase = true)) {
            sourceSet.languageSettings.optIn("kotlin.native.SymbolNameIsInternal")
            if (mode == OhosRendererBackendMode.SKIA && sourceSet.name.endsWith("Test")) {
                // This test exercises types supplied only by the Fusion source directory.
                sourceSet.kotlin.exclude("**/FusionRendererUiDvsyncTest.kt")
            }
        }
    }

    kmp.targets.configureEach { target ->
        if (target.name !in targetNames) return@configureEach
        val compilation = target.compilations.getByName("main")
        mode.backends.forEach { backend ->
            compilation.defaultSourceSet.kotlin.srcDir(
                "src/ohosMain/${backend.rendererSourceDirectory()}/kotlin"
            )
        }
        compilation.defaultSourceSet.kotlin.srcDir(
            "src/ohosMain/rendererConfig/${mode.propertyValue}/kotlin"
        )
        // Capture only serializable values — closing over KotlinNativeTarget breaks
        // configuration cache (Gradle 9 cannot serialize the target graph).
        val targetName = target.name
        val artifactName = name
        val metadataText = metadata
        val metadataFile =
            layout.buildDirectory.file(
                "classes/kotlin/$targetName/main/klib/$artifactName/default/resources/" +
                    "META-INF/compose/ohos-render-backends.properties"
            )
        compilation.compileTaskProvider.configure { task ->
            task.inputs.property("composeOhosRendererBackend", mode.propertyValue)
            task.outputs.file(metadataFile)
            task.doLast {
                metadataFile.get().asFile.apply {
                    parentFile.mkdirs()
                    writeText(metadataText)
                }
            }
        }
    }

    // Overlay topology: api (shared FQN) + fusionrenderer (incremental). fusionrenderer
    // Maven metadata does not pull api, so BOTH and FUSION must add overlay explicitly;
    // ArtifactRedirection remaps skiko-ohos* → skiko-ohos*-api for these modes.
    if (
        mode == OhosRendererBackendMode.BOTH ||
            mode == OhosRendererBackendMode.FUSION_RENDERER
    ) {
        val skikoVersion = versionCatalogVersion("skikoOhos")
        targetNames.forEach { targetName ->
            configurations
                .matching { it.name == "${targetName}CompileKlibraries" }
                .configureEach { configuration ->
                    configuration.dependencies.add(
                        dependencies.create(
                            "org.jetbrains.skiko:skiko-${targetName.lowercase()}-" +
                                "fusionrenderer:$skikoVersion"
                        )
                    )
                }
        }
    }
}

private fun String.rendererSourceDirectory(): String =
    if (this == "fusion-renderer") "fusionRenderer" else this

//endregion

private fun Project.configureOhosLogging(kmp: KotlinMultiplatformExtension) {
    val configuredLevel = providers.gradleProperty(KLOG_LEVEL).getOrElse("INFO").uppercase()
    val minimumLevel =
        when (configuredLevel) {
            "DEBUG" -> 2
            "INFO" -> 3
            "WARN" -> 4
            "ERROR" -> 5
            "NONE" -> 100
            else -> 3
        }
    val generatedDirectory = layout.buildDirectory.dir("generated/loggingConfig")
    val generateTask =
        tasks.register("generateLoggingConfig") { task ->
            task.inputs.property("minimumLogLevel", minimumLevel)
            task.outputs.dir(generatedDirectory)
            task.doLast {
                generatedDirectory
                    .get()
                    .file("androidx/compose/ui/graphics/KLogConfig.kt")
                    .asFile
                    .writeGeneratedKotlin(
                        """
                        package androidx.compose.ui.graphics

                        public object KLogConfig {
                            public const val MIN_LOG_LEVEL: Int = $minimumLevel
                        }
                        """
                    )
            }
        }
    kmp.sourceSets.getByName("commonMain").kotlin.srcDir(
        generateTask.map { it.outputs.files.singleFile }
    )
}

private fun Project.configureOhosTracing(kmp: KotlinMultiplatformExtension) {
    val enabled = providers.gradleProperty(OHOS_TRACE_ENABLED).map(String::toBoolean).getOrElse(false)
    val generatedDirectory = layout.buildDirectory.dir("generated/traceConfig")
    val generateTask =
        tasks.register("generateTraceConfig") { task ->
            task.inputs.property("ohosTraceEnabled", enabled)
            task.outputs.dir(generatedDirectory)
            task.doLast {
                generatedDirectory
                    .get()
                    .file("androidx/compose/ui/util/OhosTraceConfig.kt")
                    .asFile
                    .writeGeneratedKotlin(
                        """
                        package androidx.compose.ui.util

                        public object OhosTraceConfig {
                            public const val IS_ENABLED: Boolean = $enabled
                        }
                        """
                    )
            }
        }
    kmp.sourceSets.getByName("commonMain").kotlin.srcDir(
        generateTask.map { it.outputs.files.singleFile }
    )
}

private fun Project.isOhosLtpoDiagnosticsEnabled(): Boolean =
    providers.gradleProperty(OHOS_LTPO_DIAGNOSTICS).map(String::toBoolean).getOrElse(false)

/** Same gate as [androidx.compose.ui.platform.OhosLtpoDiagnostics.LOG_ENABLED]. */
private fun Project.isOhosLtpoDiagnosticsLogEnabled(): Boolean =
    isOhosLtpoDiagnosticsEnabled() &&
        providers.gradleProperty(KLOG_LEVEL).getOrElse("INFO").uppercase() == "DEBUG"

private fun Project.configureOhosLtpoDiagnostics(kmp: KotlinMultiplatformExtension) {
    val logEnabled = isOhosLtpoDiagnosticsLogEnabled()
    val traceEnabled =
        isOhosLtpoDiagnosticsEnabled() &&
            providers.gradleProperty(OHOS_TRACE_ENABLED).map(String::toBoolean).getOrElse(false)
    val generatedDirectory = layout.buildDirectory.dir("generated/ltpoDiagnosticsConfig")
    val generateTask =
        tasks.register("generateLtpoDiagnosticsConfig") { task ->
            task.inputs.property("ltpoDiagnosticsLogEnabled", logEnabled)
            task.inputs.property("ltpoDiagnosticsTraceEnabled", traceEnabled)
            task.outputs.dir(generatedDirectory)
            task.doLast {
                generatedDirectory
                    .get()
                    .file("androidx/compose/ui/platform/OhosLtpoDiagnosticsConfig.kt")
                    .asFile
                    .writeGeneratedKotlin(
                        """
                        package androidx.compose.ui.platform

                        internal object OhosLtpoDiagnosticsConfig {
                            internal const val LOG_ENABLED: Boolean = $logEnabled
                            internal const val TRACE_ENABLED: Boolean = $traceEnabled
                        }
                        """
                    )
            }
        }
    kmp.sourceSets.getByName("commonMain").kotlin.srcDir(
        generateTask.map { it.outputs.files.singleFile }
    )
}

/**
 * ArkTS LTPO diagnostics in ui-arkui `RenderFrameManager` use the same gate as Kotlin
 * `OhosLtpoDiagnostics.LOG_ENABLED`.
 *
 * Only registered for `:compose:ui:ui-arkui` (not `:compose:ui:ui`).
 */
private fun Project.configureOhosLtpoArkTsDiagnostics() {
    val logEnabled = isOhosLtpoDiagnosticsLogEnabled()
    val etsRelativePath =
        "src/ohosArm64Main/cpp/compose/src/main/ets/compose/LtpoDiagnosticsConfig.ets"
    val outFile = file(etsRelativePath)

    fun writeConfig() {
        outFile.parentFile.mkdirs()
        outFile.writeText(
            """
            /*
             * Copyright (c) 2026 Huawei Device Co., Ltd.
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
             *
             * GENERATED by generateLtpoArkTsDiagnosticsConfig — do not edit.
             * Gate: androidx.ohosLtpoDiagnostics=true && androidx.kLogLevel=DEBUG
             */
            export const LTPO_DIAGNOSTICS_ENABLED: boolean = $logEnabled
            """.trimIndent() + "\n"
        )
    }

    // Eager write so Demo/HAR consumers see the flag without compiling ui-arkui Kotlin first.
    writeConfig()
    val generateTask =
        tasks.register("generateLtpoArkTsDiagnosticsConfig") { task ->
            task.inputs.property("ltpoArkTsDiagnosticsLogEnabled", logEnabled)
            task.outputs.file(outFile)
            task.doLast { writeConfig() }
        }
    tasks.matching { it.name.contains("compileKotlinOhos") }.configureEach {
        it.dependsOn(generateTask)
    }
}

private fun File.writeGeneratedKotlin(contents: String) {
    parentFile.mkdirs()
    writeText(contents.trimIndent() + "\n")
}
