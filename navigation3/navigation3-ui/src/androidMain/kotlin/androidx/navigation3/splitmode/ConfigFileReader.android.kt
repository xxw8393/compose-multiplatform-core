/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

/** Android does not read split mode config files from bundled assets. */
internal actual fun readConfigFileContent(fileName: String): String? {
    return null
}

internal actual fun loadSplitModeConfigFromPlatform(): SplitModeConfig? = null
