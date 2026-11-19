/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */
package androidx.compose.runtime

import androidx.compose.runtime.platform.SynchronizedObject
import androidx.compose.runtime.platform.makeSynchronizedObject
//region eazytec exposemakeSynchronizedObject
public class Lock @PublishedApi internal constructor(
    @PublishedApi internal val impl: SynchronizedObject
)
/* Create a regular lock */
public fun platformLockObject(): Lock = Lock(makeSynchronizedObject())
public inline fun <R> synchronized(lock: Lock, block: () -> R): R {
    return androidx.compose.runtime.platform.synchronized(lock.impl, block)
}
// endregion
