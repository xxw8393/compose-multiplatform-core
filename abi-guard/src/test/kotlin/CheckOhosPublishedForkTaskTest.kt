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

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder

class CheckOhosPublishedForkTaskTest {
    private fun task(
        dumpText: String? = null,
        requireBothTargets: Boolean = true,
        modulePath: String = ":compose:ui:ui",
    ): CheckOhosPublishedForkTask {
        val project = ProjectBuilder.builder().build()
        val onDisk =
            dumpText?.let { body ->
                Files.createTempFile("fork-dump-", ".api").toFile().also { it.writeText(body.trimIndent()) }
            }
        val registered = project.tasks.register("fork", CheckOhosPublishedForkTask::class.java)
        registered.configure {
            this.modulePath.set(modulePath)
            requireOhosTargets.set(requireBothTargets)
            if (onDisk != null) {
                dumpFile.set(onDisk)
            }
        }
        return registered.get()
    }

    @Test fun skippedWhenOnlyOneOhosTargetEnabled() {
        task(
            dumpText =
                """
                // Targets: [ohosArm64]
                final fun sample/onlyArm()
                """.trimIndent(),
            requireBothTargets = false,
        ).check()
    }

    @Test fun missingDumpFailsWhenBothTargetsRequired() {
        assertFailsWith<GradleException> {
            task(dumpText = null, requireBothTargets = true).check()
        }
    }

    @Test fun incompleteHeaderFailsWhenBothTargetsRequired() {
        assertFailsWith<GradleException> {
            task(
                """
                // Targets: [ohosArm64]
                final fun sample/onlyArm()
                """,
                requireBothTargets = true,
            ).check()
        }
    }

    @Test fun forkInDumpFailsCheck() {
        assertFailsWith<GradleException> {
            task(
                """
                // Targets: [ohosArm64, ohosX64]
                // Targets: [ohosArm64]
                final fun sample/armOnly()
                """,
            ).check()
        }
    }

    @Test fun consistentDumpPasses() {
        task(
            """
            // Targets: [ohosArm64, ohosX64]
            final fun sample/shared()
            """,
        ).check()
    }
}
