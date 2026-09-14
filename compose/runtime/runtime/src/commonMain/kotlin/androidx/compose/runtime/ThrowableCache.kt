/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.runtime

import kotlinx.coroutines.CancellationException

// region Tencent Code
/**
 * Global flag to enable/disable cached throwable usage for performance optimization.
 */
public var ComposeEnableCachedThrowable: Boolean = true

/**
 * Enable or disable the cached throwable feature.
 */
public fun enableCachedThrowable(enable: Boolean) {
    ComposeEnableCachedThrowable = enable
}

/**
 * Cache for reusable throwable instances to reduce allocation overhead.
 */
public object ThrowableCache {
    private val cachedCancellationException: CancellationException = 
        CancellationException("Global cache jobCancellationException")

    public val jobCancellationException: CancellationException? = 
        if (ComposeEnableCachedThrowable) cachedCancellationException else null
}
// endregion

