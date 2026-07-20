/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform.textinput

import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Simple delay executor used to debounce IME attach/detach operations on OHOS.
 */
internal class DelayExecutor(
    private val delayTime: Duration
) {
    fun execute(task: Runnable) {
        CoroutineScope(Dispatchers.Default).launch {
            delay(delayTime.inWholeMilliseconds)
            withContext(Dispatchers.Main) {
                task.run()
            }
        }
    }
}
