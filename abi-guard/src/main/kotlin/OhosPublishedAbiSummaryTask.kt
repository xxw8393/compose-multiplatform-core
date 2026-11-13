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

import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.tasks.TaskAction

/**
 * Prints a banner after the published OHOS dumps exist.
 * Exit codes written for scripts/ohos-klib-abi.sh: 0 match, 1 ABI break or fork, 2 missing dump/baseline.
 */
abstract class OhosPublishedAbiSummaryTask : DefaultTask() {
    @TaskAction
    fun summarize() {
        val rows = OhosPublishedAbiModules.modules.map { module -> inspect(module) }
        val matched = rows.count { it.status == Status.MATCH }
        val diffs = rows.filter { it.status == Status.DIFF }
        val missing = rows.filter { it.status == Status.MISSING }
        val forks = rows.flatMap { row -> row.forks.map { fork -> row to fork } }
        val exit =
            when {
                missing.isNotEmpty() -> 2
                diffs.isNotEmpty() || forks.isNotEmpty() -> 1
                else -> 0
            }
        val status =
            when (exit) {
                0 -> "OK"
                2 -> "ENV"
                else -> "FAILED"
            }

        val report =
            project.layout.buildDirectory.file("ohos-published-abi/check-report.txt").get().asFile
        report.parentFile.mkdirs()
        report.writeText(
            renderReport(rows, matched, diffs.size, forks.size, missing.size, status, exit, report)
        )
        project.layout.buildDirectory.file("ohos-published-abi/exit-code").get().asFile.writeText("$exit\n")

        rows.forEach { row ->
            when (row.status) {
                Status.MATCH ->
                    logger.lifecycle("OK    ${row.shortName}  ${row.baselinePath}  arm64/x64=${row.archNote}")
                Status.DIFF -> logger.lifecycle("DIFF  ${row.shortName}  ${row.baselinePath}")
                Status.MISSING -> logger.lifecycle("MISSING  ${row.shortName}  ${row.detail}")
            }
        }
        forks.forEach { (row, fork) ->
            logger.lifecycle("FORK  ${row.shortName}  $fork")
        }

        val banner =
            buildString {
                val title = "OHOS PUBLISHED ABI CHECK"
                val totals =
                    "modules=${rows.size}  matched=$matched  diffs=${diffs.size}  " +
                        "forks=${forks.size}  missing=${missing.size}"
                val width = maxOf(28, title.length, totals.length)
                val rule = "=".repeat(width)
                appendLine(rule)
                appendLine(title)
                appendLine(totals)
                appendLine("result=$status")
                appendLine("exit=$exit")
                appendLine("report=${report.absolutePath}")
                appendLine(rule)
                appendLine("OHOS_PUBLISHED_ABI_EXIT=$exit")
            }
        logger.lifecycle(banner)

        if (exit != 0) {
            throw GradleException(
                "OHOS published ABI check $status (exit=$exit). See ${report.absolutePath}"
            )
        }
    }

    private fun inspect(module: OhosPublishedAbiModule): Row {
        val moduleProject = project.rootProject.project(module.projectPath)
        val dump =
            moduleProject.layout.buildDirectory
                .file("kotlin/abi/${moduleProject.name}.klib.api")
                .get()
                .asFile
        val baseline =
            project.rootProject.file(
                "${OhosPublishedAbiModules.baselineDirRelative(module.shortName)}/" +
                    "${moduleProject.name}.klib.api"
            )
        val relative = baseline.relativeTo(project.rootProject.rootDir).path
        if (!dump.isFile || !baseline.isFile) {
            val detail =
                buildString {
                    if (!dump.isFile) append("current dump missing: ${dump.path}")
                    if (!baseline.isFile) {
                        if (isNotEmpty()) append("; ")
                        append("baseline missing: $relative")
                    }
                }
            return Row(module.shortName, relative, Status.MISSING, detail, emptyList(), "n/a")
        }
        val current = dump.readText()
        val reference = baseline.readText()
        val status = if (current == reference) Status.MATCH else Status.DIFF
        val forkResult = detectOhosPublishedFork(dump)
        val bothRequired = (moduleProject.tasks.getByName(OhosPublishedAbiModules.FORK_TASK_NAME) as CheckOhosPublishedForkTask)
            .requireOhosTargets.get()
        if (bothRequired && forkResult.headerMissesOhos) {
            return Row(module.shortName, relative, Status.MISSING,
                "dump is missing a configured OHOS architecture: ${forkResult.headerTargets}", emptyList(), "incomplete")
        }
        val archNote =
            if (forkResult.headerMissesOhos) {
                "single-target(${forkResult.headerTargets.joinToString()})"
            } else {
                "consistent"
            }
        return Row(
            shortName = module.shortName,
            baselinePath = relative,
            status = status,
            detail = "",
            forks = forkResult.forks,
            archNote = archNote,
        )
    }

    private fun renderReport(
        rows: List<Row>,
        matched: Int,
        diffCount: Int,
        forkCount: Int,
        missingCount: Int,
        status: String,
        exit: Int,
        report: File,
    ): String =
        buildString {
            appendLine("OHOS PUBLISHED ABI CHECK")
            appendLine(
                "modules=${rows.size}  matched=$matched  diffs=$diffCount  " +
                    "forks=$forkCount  missing=$missingCount"
            )
            appendLine("result=$status")
            appendLine("exit=$exit")
            appendLine("report=${report.absolutePath}")
            appendLine()
            rows.forEach { row ->
                appendLine("${row.status}  ${row.shortName}  ${row.baselinePath}  ${row.detail}".trim())
                row.forks.forEach { appendLine("FORK  ${row.shortName}  $it") }
            }
        }

    private enum class Status { MATCH, DIFF, MISSING }

    private data class Row(
        val shortName: String,
        val baselinePath: String,
        val status: Status,
        val detail: String,
        val forks: List<String>,
        val archNote: String,
    )
}
