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
import kotlin.test.assertTrue

class OhosPublishedAbiKlibApiHeaderTest {
    @Test fun prependIsIdempotent() {
        val file = Files.createTempFile("klib-api-", ".api").toFile()
        try {
            file.writeText("// Klib ABI Dump\nfinal fun sample/x()\n")
            prependKlibApiLicenseHeaderIfAbsent(file)
            val once = file.readText()
            assertTrue(once.startsWith(KLIB_API_LICENSE_MARKER))
            prependKlibApiLicenseHeaderIfAbsent(file)
            assertEquals(once, file.readText())
        } finally {
            file.delete()
        }
    }
}