/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

package androidx.compose.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import kotlin.math.roundToInt
import kotlin.time.TimeSource

/**
 * UI-thread timeline for a linear translation. All controller modes consume the same values.
 * [motionId] identifies a flight (change it on seek/reuse); ordinary per-frame position updates do
 * not restart native interpolation. The application retains its logical timeline for hit tests. One
 * state may be attached to one [linearMotion] modifier at a time.
 */
class LinearMotionState {
    internal var x = 0f
    internal var y = 0f
    internal var targetX = 0f
    internal var targetY = 0f
    internal var remainingMillis = 0L
    internal var running = false
    internal var rate = 1f
    private var motionId: Any? = null
    internal var onUpdate: ((Boolean) -> Unit)? = null
    internal var onDraw: ((Canvas) -> Unit)? = null
    internal var autonomous = false
        private set

    internal var startWhenReady = false
        private set

    private var updatedAt = TimeSource.Monotonic.markNow()
    private var onNativeStarted: (() -> Unit)? = null
    internal var onNativeFallback: (() -> Unit)? = null
        private set

    internal val elapsedMillis: Long
        get() =
            if (autonomous && running && !startWhenReady) updatedAt.elapsedNow().inWholeMilliseconds
            else 0L

    internal fun remainingAt(elapsedMillis: Long): Long {
        val elapsed =
            if (autonomous && running && !startWhenReady)
                (elapsedMillis.coerceAtLeast(0L) * rate).toLong()
            else 0L
        return (remainingMillis - elapsed).coerceAtLeast(0L)
    }

    internal fun positionAt(elapsedMillis: Long): Offset {
        if (!running) return Offset(x, y)
        if (remainingMillis == 0L) return Offset(targetX, targetY)
        val fraction = 1f - remainingAt(elapsedMillis).toFloat() / remainingMillis
        return Offset(x + (targetX - x) * fraction, y + (targetY - y) * fraction)
    }

    internal fun nativeStarted() {
        if (!startWhenReady) return
        startWhenReady = false
        updatedAt = TimeSource.Monotonic.markNow()
        val callback = onNativeStarted
        onNativeStarted = null
        callback?.invoke()
    }

    /**
     * [autonomous] lets the native backend extrapolate this sample between application events. It
     * requires no per-frame updates. For a newly admitted item, [startWhenReady] holds the supplied
     * origin and full duration until its native flight is submitted; [onNativeStarted] then lets
     * the application anchor its logical timeline to the same start instant.
     */
    fun update(
        x: Float,
        y: Float,
        targetX: Float,
        targetY: Float,
        remainingDurationMillis: Long,
        running: Boolean,
        motionId: Any,
        playbackRate: Float = 1f,
        autonomous: Boolean = false,
        startWhenReady: Boolean = false,
        onNativeStarted: (() -> Unit)? = null,
        onNativeFallback: (() -> Unit)? = null,
    ) {
        require(x.isFinite() && y.isFinite() && targetX.isFinite() && targetY.isFinite())
        require(remainingDurationMillis >= 0 && playbackRate.isFinite() && playbackRate > 0f)
        val reset =
            this.motionId !== motionId ||
                this.targetX != targetX ||
                this.targetY != targetY ||
                this.running != running ||
                (!running && (this.x != x || this.y != y)) ||
                rate != playbackRate
        this.x = x
        this.y = y
        this.targetX = targetX
        this.targetY = targetY
        this.remainingMillis = remainingDurationMillis
        this.running = running
        this.rate = playbackRate
        this.motionId = motionId
        this.autonomous = autonomous
        this.startWhenReady = startWhenReady && (reset || this.startWhenReady)
        this.onNativeStarted = if (this.startWhenReady) onNativeStarted else null
        this.onNativeFallback = onNativeFallback
        if (autonomous) updatedAt = TimeSource.Monotonic.markNow()
        onUpdate?.invoke(reset)
    }
}

/** The first draw places the layer at this position. A later draw submits only the endpoint. */
internal class NativeLinearMotionDriver(origin: Offset) {
    val originX = origin.x.roundToInt()
    val originY = origin.y.roundToInt()
    var needsSubmission = true
        private set

    fun stop(state: LinearMotionState, elapsedMillis: Long, place: (Float, Float) -> Unit) {
        if (needsSubmission) return
        val position = state.positionAt(elapsedMillis)
        place(position.x - originX, position.y - originY)
    }

    fun update(
        state: LinearMotionState,
        elapsedMillis: Long,
        submit: (Float, Float, Int) -> Boolean,
        place: (Float, Float) -> Unit,
    ): Boolean {
        if (!needsSubmission) return true
        val x = state.targetX - originX
        val y = state.targetY - originY
        val remaining = state.remainingAt(elapsedMillis)
        if (remaining == 0L) {
            place(x, y)
        } else {
            val duration = (remaining / state.rate).toLong().coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            if (!submit(x, y, duration)) return false
        }
        needsSubmission = false
        state.nativeStarted()
        return true
    }
}
