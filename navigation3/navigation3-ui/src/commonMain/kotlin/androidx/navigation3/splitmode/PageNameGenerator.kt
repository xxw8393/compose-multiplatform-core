/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.navigation3.runtime.NavEntry

// region ohos
/** UI-local copy so redirected Navigation3 Runtime variants need only the upstream API surface. */
internal fun generatePageName(contentKey: Any): String {
    val raw = contentKey.toString().trim()
    val normalized =
        raw.substringBefore('(')
            .substringBefore('@')
            .substringAfterLast('.')
            .substringAfterLast('$')
            .trim()

    return normalized.ifEmpty { raw }
}

internal fun <T : Any> NavEntry<T>.pageName(): String = generatePageName(contentKey)
// endregion
