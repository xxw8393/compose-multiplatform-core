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

/** First line of [KLIB_API_LICENSE_HEADER]; used to detect an already-prefixed dump. */
const val KLIB_API_LICENSE_MARKER = "// Copyright (c) 2026 Huawei Device Co., Ltd."

val KLIB_API_LICENSE_HEADER =
    """
    // Copyright (c) 2026 Huawei Device Co., Ltd.
    // Licensed under the Apache License, Version 2.0 (the "License");
    // you may not use this file except in compliance with the License.
    // You may obtain a copy of the License at
    //
    //     http://www.apache.org/licenses/LICENSE-2.0
    //
    // Unless required by applicable law or agreed to in writing, software
    // distributed under the License is distributed on an "AS IS" BASIS,
    // WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    // See the License for the specific language governing permissions and
    // limitations under the License.
    //
    """.trimIndent() + "\n"

fun prependKlibApiLicenseHeaderIfAbsent(file: File) {
    if (!file.isFile) return
    val text = file.readText()
    if (text.startsWith(KLIB_API_LICENSE_MARKER)) return
    file.writeText(KLIB_API_LICENSE_HEADER + text)
}