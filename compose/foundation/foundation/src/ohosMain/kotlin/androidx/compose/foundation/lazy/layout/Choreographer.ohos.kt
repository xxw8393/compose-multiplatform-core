/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.foundation.lazy.layout

import androidx.compose.runtime.staticCompositionLocalOf

val LocalChoreographer = staticCompositionLocalOf<Choreographer> { AbsentChoreographer }

/**
 * Simple version of single-threadedChoreographer,Used only in the main thread,Thread safety is not implemented
 * */
open class Choreographer {

    /**
     * Draw Timestamp
     * */
    private var drawingTimeNs = 0L

    /**
     * Get drawing timestamp,unitns
     * */
    open fun getDrawingTimeNs(): Long = drawingTimeNs

    /**
     * Time to trigger Draw
     * */
    open fun onDraw(timestamp: Long) {
        drawingTimeNs = timestamp
    }
}

internal object AbsentChoreographer : Choreographer() {
    override fun getDrawingTimeNs(): Long =
        error("CompositionLocal LocalChoreographer not provided")

    override fun onDraw(timestamp: Long) =
        error("CompositionLocal LocalChoreographer not provided")
}