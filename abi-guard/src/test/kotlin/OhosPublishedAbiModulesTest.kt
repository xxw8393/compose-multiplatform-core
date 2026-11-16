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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OhosPublishedAbiModulesTest {
    @Test fun catalogListsFortySixModules() {
        assertEquals(46, OhosPublishedAbiModules.modules.size)
        assertEquals(46, OhosPublishedAbiModules.EXPECTED_COUNT)
    }

    @Test fun projectPathToModuleLookup() {
        val ui = OhosPublishedAbiModules.projectPathToModule[":compose:ui:ui"]
        requireNotNull(ui)
        assertEquals("ui", ui.shortName)
    }

    @Test fun projectNameUsesLeafSegment() {
        assertEquals("runtime", OhosPublishedAbiModules.projectName(":compose:runtime:runtime"))
        assertEquals("navigation3-ui", OhosPublishedAbiModules.projectName(":navigation3:navigation3-ui"))
    }

    @Test fun baselineDirRelative() {
        assertEquals(
            "abi-guard/baselines/published/ui-adaptive",
            OhosPublishedAbiModules.baselineDirRelative("ui-adaptive"),
        )
    }

    @Test fun parseArtifactsTxtIgnoresBlankLinesAndComments() {
        val parsed =
            OhosPublishedAbiModules.parseArtifactsTxt(
                """
                # catalog
                adaptive	:compose:material3:adaptive:adaptive

                ui	:compose:ui:ui
                """.trimIndent()
            )
        assertEquals(2, parsed.size)
        assertEquals("adaptive", parsed[0].shortName)
        assertEquals(":compose:ui:ui", parsed[1].projectPath)
    }

    @Test fun parseArtifactsTxtRejectsInvalidRows() {
        assertFailsWith<IllegalArgumentException> {
            OhosPublishedAbiModules.parseArtifactsTxt("only-one-column")
        }
        assertFailsWith<IllegalArgumentException> {
            OhosPublishedAbiModules.parseArtifactsTxt("a\tb\tc")
        }
    }

    @Test fun verifyArtifactsCatalogMatchesCheckedInList() {
        OhosPublishedAbiModules.verifyArtifactsCatalog(locateRepoRoot())
    }

    @Test fun verifyArtifactsCatalogFailsWhenArtifactsMissing() {
        val empty = File.createTempFile("abi-root", null)
        empty.delete()
        val dir = File(empty.parentFile, "abi-guard-empty-${System.nanoTime()}").apply { mkdirs() }
        try {
            assertFailsWith<IllegalStateException> {
                OhosPublishedAbiModules.verifyArtifactsCatalog(dir)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun verifyArtifactsCatalogFailsOnDrift() {
        val sandbox = createSandboxRoot()
        try {
            val artifacts = File(sandbox, OhosPublishedAbiModules.ARTIFACTS_RELATIVE_PATH)
            artifacts.parentFile.mkdirs()
            artifacts.writeText("bogus\t:fake:module\n")
            assertFailsWith<IllegalStateException> {
                OhosPublishedAbiModules.verifyArtifactsCatalog(sandbox)
            }
        } finally {
            sandbox.deleteRecursively()
        }
    }

    private fun createSandboxRoot(): File {
        val parent = File(System.getProperty("java.io.tmpdir"))
        return File(parent, "abi-guard-sandbox-${System.nanoTime()}").apply { mkdirs() }
    }

    private fun locateRepoRoot(): File {
        var dir = File(System.getProperty("user.dir"))
        repeat(8) {
            if (File(dir, OhosPublishedAbiModules.ARTIFACTS_RELATIVE_PATH).isFile) return dir
            val parent = dir.parentFile
            if (parent == null) return@repeat
            dir = parent
        }
        val abiGuard = File(System.getProperty("user.dir"))
        if (File(abiGuard, "baselines/published/artifacts.txt").isFile) {
            return abiGuard.parentFile ?: error("repo root not found")
        }
        error("repo root not found (missing ${OhosPublishedAbiModules.ARTIFACTS_RELATIVE_PATH})")
    }
}
