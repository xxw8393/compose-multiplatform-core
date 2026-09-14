/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.node

//region ohos
/** Keeps the OHOS runtime switch out of source sets shared with redirected runtime targets. */
internal object OhosParallelRenderConfiguration {
    internal var isEnabled: () -> Boolean = { false }
}
//endregion
