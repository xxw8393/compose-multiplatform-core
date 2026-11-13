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

import groovy.lang.Closure
import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.execution.TaskExecutionGraph
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

private val OHOS_TARGET_LINE = Regex("""// Targets:\s*\[([^\]]*)]""")

/**
 * `abiValidation()` has no target allow-list. Drop JVM inputs and every klib target other than
 * ohosArm64 / ohosX64, and do not infer the removed targets from an older baseline.
 *
 * Call this from a configure action registered after KGP has added every target
 * (see `gradle.projectsEvaluated` in the root build).
 */
fun restrictDumpToOhosTargets(task: Task) {
    @Suppress("UNCHECKED_CAST")
    val klib = task.property("klib") as ListProperty<Any>
    @Suppress("UNCHECKED_CAST")
    val jvm = task.property("jvm") as ListProperty<Any>
    @Suppress("UNCHECKED_CAST")
    val unsupported = task.property("unsupportedTargets") as SetProperty<Any>

    val ohosTargets =
        klib.get().filter { info ->
            val targetName = info.javaClass.getMethod("getTargetName").invoke(info) as String
            targetName == OhosPublishedAbiModules.OHOS_ARM ||
                targetName == OhosPublishedAbiModules.OHOS_X64
        }
    klib.set(ohosTargets)
    jvm.set(emptyList())
    unsupported.set(emptySet())
    // Lock the filtered inputs. KGP registers every target with ListProperty.add; a later
    // add() would put iOS/JVM back into the dump.
    klib.finalizeValue()
    jvm.finalizeValue()
    unsupported.finalizeValue()
}

private val ABI_ENTRY_TASKS =
    setOf(
        "dumpOhosPublishedAbi",
        "checkOhosPublishedAbi",
        "updateOhosPublishedAbi",
        "checkOhosPublishedFork",
        "ohosPublishedAbiSummary",
        "internalDumpKotlinAbi",
        "checkKotlinAbi",
        "updateKotlinAbi",
    )

/**
 * `klib.add(...)` attaches each target's compile task as a dependency of the dump. Replacing the
 * property removes those targets from the dump text, but the task dependencies stay. When the
 * requested tasks are the ABI gate, skip the non-OHOS compiles so JVM/iOS are not built.
 */
fun dropNonOhosDumpDependencies(project: Project, dumpTaskName: String) {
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
                    if (!isNonOhosCompileDependency(dependency.name)) return@forEach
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

private fun isNonOhosCompileDependency(name: String): Boolean {
    if (name.contains("Ohos")) return false
    return name.contains("Ios") || name.contains("Jvm") || name.contains("jvm") || name.startsWith("ios")
}

@CacheableTask
abstract class CheckOhosPublishedForkTask : DefaultTask() {
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val dumpFile: RegularFileProperty

    @get:Input
    abstract val modulePath: Property<String>

    @get:Input
    abstract val requireOhosTargets: Property<Boolean>

    @TaskAction
    fun check() {
        if (!requireOhosTargets.get()) {
            logger.lifecycle(
                "OHOS published fork check skipped for {}: ohosArm64 and ohosX64 are not both enabled",
                modulePath.get(),
            )
            return
        }
        val dump = dumpFile.orNull?.asFile
        if (dump == null || !dump.isFile) {
            throw GradleException(
                "[OHOS-PUBLISHED-ABI-CONFIG] Missing klib ABI dump for ${modulePath.get()}: " +
                    "${dumpFile.orNull?.asFile?.path}. Compile ohosArm64/ohosX64 then rerun."
            )
        }
        val result = detectOhosPublishedFork(dump)
        if (result.headerMissesOhos) {
            throw GradleException(
                "[OHOS-PUBLISHED-ABI-CONFIG] ${modulePath.get()} dump does not list both " +
                    "${OhosPublishedAbiModules.OHOS_ARM} and ${OhosPublishedAbiModules.OHOS_X64}.\n" +
                    "Dump: ${dump.path}\nHeader: ${result.headerTargets}"
            )
        }
        if (result.forks.isNotEmpty()) {
            val sample = result.forks.take(20).joinToString("\n") { "  - $it" }
            throw GradleException(
                "[OHOS-PUBLISHED-ABI-BREAK] ${modulePath.get()} ohosArm64 / ohosX64 public ABI " +
                    "forked (${result.forks.size} declaration group(s)).\n$sample"
            )
        }
    }
}

data class OhosPublishedForkResult(
    val headerTargets: List<String>,
    val headerMissesOhos: Boolean,
    val forks: List<String>,
)

fun detectOhosPublishedFork(dump: File): OhosPublishedForkResult {
    val lines = dump.readLines()
    val header =
        lines.firstNotNullOfOrNull { line ->
            OHOS_TARGET_LINE.matchEntire(line.trim())?.groupValues?.get(1)
        }
    val headerTargets =
        header?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    val headerHasBoth =
        OhosPublishedAbiModules.OHOS_ARM in headerTargets &&
            OhosPublishedAbiModules.OHOS_X64 in headerTargets
    if (!headerHasBoth) {
        // A single-architecture dump (only one enabled OHOS target) is not a fork.
        // The fork task reports a missing header only when both targets are enabled.
        return OhosPublishedForkResult(headerTargets, headerMissesOhos = true, forks = emptyList())
    }

    val aliases = lines.mapNotNull { line ->
        val match = Regex("""// Alias:\s*(\S+)\s*=>\s*\[([^]]*)]""").matchEntire(line.trim()) ?: return@mapNotNull null
        match.groupValues[1] to match.groupValues[2].split(',').map { it.trim() }.toSet()
    }.toMap()
    val forks = mutableListOf<String>()
    for ((index, line) in lines.withIndex()) {
        // The first Targets line is the library header, not a declaration selector.
        if (line.trim().startsWith("// Alias:")) continue
        val match = OHOS_TARGET_LINE.matchEntire(line.trim()) ?: continue
        val targets = match.groupValues[1].split(',').flatMap { name -> aliases[name.trim()] ?: setOf(name.trim()) }.toSet()
        if ((OhosPublishedAbiModules.OHOS_ARM in targets) != (OhosPublishedAbiModules.OHOS_X64 in targets)) {
            val declaration = lines.drop(index + 1).firstOrNull { it.isNotBlank() && !it.trimStart().startsWith("//") }
            forks += "${declaration?.trim().orEmpty()}  targets=$targets"
        }
    }
    return OhosPublishedForkResult(headerTargets, headerMissesOhos = false, forks)
}
