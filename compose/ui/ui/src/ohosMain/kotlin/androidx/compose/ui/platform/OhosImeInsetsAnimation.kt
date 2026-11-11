/*
 * Copyright 2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Shared keyboard height for OHOS insets and legacy keyboard-overlap consumers. */
internal class OhosImeInsetsAnimation(
    initialHeightPx: Float,
    private val coroutineScope: CoroutineScope,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    var heightPx by mutableFloatStateOf(initialHeightPx)
        private set

    private var targetHeightPx = initialHeightPx
    private var animationJob: Job? = null
    private var isDisposed = false
    private var pendingSystemAnimation: PendingSystemAnimation? = null

    fun prepareSystemAnimation(showing: Boolean, spec: OhosImeAnimationSpec) {
        if (isDisposed) return
        val pending = PendingSystemAnimation(showing, spec, timeSource.markNow(), heightPx)
        pendingSystemAnimation = pending
        // The avoid-area event may have arrived before the system animation parameters.
        if (showing == (targetHeightPx > 0f)) {
            if (heightPx != targetHeightPx) {
                animateSystemTo(targetHeightPx, spec, pending.startedAt, pending.startHeightPx)
            }
        }
    }

    fun animateTo(targetHeightPx: Float, animate: Boolean = true) {
        if (isDisposed || !targetHeightPx.isFinite() || targetHeightPx < 0f) return
        if (this.targetHeightPx == targetHeightPx) return
        val pending = pendingSystemAnimation
        if (pending != null && pending.showing == (targetHeightPx > 0f)) {
            // Only the window's actual avoid area supplies the target height.
            if (
                pending.spec.durationMillis > 0.0 &&
                    pending.startedAt.elapsedNow().inWholeNanoseconds / 1_000_000.0 <
                        pending.spec.durationMillis
            ) {
                // Keep the timing parameters for further target changes in this animation.
                animateSystemTo(
                    targetHeightPx,
                    pending.spec,
                    pending.startedAt,
                    pending.startHeightPx,
                )
            } else {
                pendingSystemAnimation = null
                updateImmediately(targetHeightPx)
            }
            return
        }
        pendingSystemAnimation = null
        if (animate) {
            animateSystemTo(targetHeightPx, CompatibilityAnimation)
        } else {
            updateImmediately(targetHeightPx)
        }
    }

    private fun updateImmediately(targetHeightPx: Float) {
        animationJob?.cancel()
        this.targetHeightPx = targetHeightPx
        heightPx = targetHeightPx
    }

    fun animateSystemTo(
        targetHeightPx: Float,
        spec: OhosImeAnimationSpec,
        startedAt: TimeMark = timeSource.markNow(),
        startHeightPx: Float = heightPx,
    ) {
        if (isDisposed || !targetHeightPx.isFinite() || targetHeightPx < 0f) return
        animationJob?.cancel()
        this.targetHeightPx = targetHeightPx
        // Include the time spent waiting for avoid-area and frame callbacks.
        if (spec.durationMillis <= 0.0 || startHeightPx == targetHeightPx) {
            heightPx = targetHeightPx
            return
        }
        animationJob =
            coroutineScope.launch {
                while (isActive) {
                    val finished = withFrameNanos {
                        val elapsedMillis = startedAt.elapsedNow().inWholeNanoseconds / 1_000_000.0
                        val finished = elapsedMillis >= spec.durationMillis
                        val nextHeight =
                            if (finished) {
                                targetHeightPx
                            } else {
                                (startHeightPx +
                                        (targetHeightPx - startHeightPx) *
                                            spec.fractionAt(elapsedMillis))
                                    .coerceAtLeast(0f)
                            }
                        // Publish before this VSync enters Compose layout and its invalidation
                        // gate.
                        if (heightPx != nextHeight) {
                            heightPx = nextHeight
                            Snapshot.sendApplyNotifications()
                        }
                        finished
                    }
                    if (finished) break
                }
            }
    }

    fun dispose() {
        isDisposed = true
        pendingSystemAnimation = null
        animationJob?.cancel()
    }

    private class PendingSystemAnimation(
        val showing: Boolean,
        val spec: OhosImeAnimationSpec,
        val startedAt: TimeMark,
        val startHeightPx: Float,
    )

    private object CompatibilityAnimation : OhosImeAnimationSpec {
        // Used only when the system does not provide usable animation parameters.
        override val durationMillis = 250.0

        override fun fractionAt(elapsedMillis: Double): Float {
            val fraction = (elapsedMillis / durationMillis).toFloat().coerceIn(0f, 1f)
            return fraction * fraction * (3f - 2f * fraction)
        }
    }
}
