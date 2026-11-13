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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OhosPublishedAbiForkTest {
    private fun inspect(body: String): OhosPublishedForkResult {
        val file = Files.createTempFile("ohos-abi-", ".api").toFile()
        return try { file.writeText(body.trimIndent()); detectOhosPublishedFork(file) } finally { file.delete() }
    }

    @Test fun sharedDeclarationsAreNotForks() {
        val result = inspect("""
            // Klib ABI Dump
            // Targets: [ohosArm64, ohosX64]
            final fun sample/shared()
        """)
        assertFalse(result.headerMissesOhos)
        assertTrue(result.forks.isEmpty())
    }

    @Test fun forkReportNamesTheFollowingDeclaration() {
        val result = inspect("""
            // Targets: [ohosArm64, ohosX64]
            final fun sample/previous()
            // Targets: [ohosArm64]
            final fun sample/armOnly()
        """)
        assertEquals(1, result.forks.size)
        assertTrue(result.forks.single().contains("armOnly"))
        assertFalse(result.forks.single().contains("previous"))
    }

    @Test fun firstDeclarationCanBeAFork() {
        assertEquals(1, inspect("""
            // Targets: [ohosArm64, ohosX64]
            // Targets: [ohosX64]
            final fun sample/x64Only()
        """).forks.size)
    }

    @Test fun sharedAliasIsExpanded() {
        assertTrue(inspect("""
            // Targets: [ohosArm64, ohosX64]
            // Alias: ohos => [ohosArm64, ohosX64]
            // Targets: [ohos]
            final fun sample/shared()
        """).forks.isEmpty())
    }

    @Test fun singleTargetIsReportedAsMissingOtherArchitecture() {
        val result = inspect("""
            // Targets: [ohosArm64]
            final fun sample/armOnly()
        """)
        assertTrue(result.headerMissesOhos)
        assertTrue(result.forks.isEmpty())
    }

    @Test fun missingHeaderDoesNotPassAsSharedAbi() {
        assertTrue(inspect("final fun sample/unknown()").headerMissesOhos)
    }

    @Test fun reportsMultipleForks() {
        val result = inspect("""
            // Targets: [ohosArm64, ohosX64]
            final fun sample/shared()
            // Targets: [ohosArm64]
            final fun sample/a()
            // Targets: [ohosX64]
            final fun sample/b()
        """)
        assertEquals(2, result.forks.size)
    }

    @Test fun skipsAliasCommentLinesWhenScanning() {
        val result = inspect("""
            // Targets: [ohosArm64, ohosX64]
            // Alias: ohos => [ohosArm64, ohosX64]
            final fun sample/shared()
        """)
        assertTrue(result.forks.isEmpty())
    }

    @Test fun checkedInBaselinesCoverBothArchitectures() {
        OhosPublishedAbiModules.modules.forEach { module ->
            val projectName = OhosPublishedAbiModules.projectName(module.projectPath)
            val baseline =
                java.io.File("baselines/published/${module.shortName}/$projectName.klib.api")
            val result = detectOhosPublishedFork(baseline)
            assertFalse(result.headerMissesOhos, baseline.path)
            assertTrue(result.forks.isEmpty(), baseline.path)
        }
    }
}
