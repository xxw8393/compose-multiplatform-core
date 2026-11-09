/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

/**
 * desktop: no split-mode config parsing on this platform.
 *
 * [readConfigFileContent] returns null here, so [SplitModeConfigLoader.loadFromFile]
 * never invokes this bridge.
 */
internal actual fun parseAndValidateSplitModeConfig(jsonContent: String): SplitModeConfig? = null
