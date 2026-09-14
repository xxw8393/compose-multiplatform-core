/*
 * Copyright 2026 Eazytec Co., Ltd.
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
/** Mouse wheel and trackpad page-flip input handling. */

package androidx.compose.ui.adaptive.tabs.overscroll

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.adaptive.tabs.model.PageFlipMode
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

private const val WheelSingleThresholdPx = 48f

/** Idle duration before snap after continuous wheel/trackpad scroll stops. */
internal const val TabsContinuousScrollIdleMs = 100L

/**
 * Mouse wheel / trackpad page-flip input.
 *
 * - [PageFlipMode.SINGLE]: one sustained wheel gesture = at most one page flip. Uses a
 *   "session lock" — after flipping, further wheel events are consumed but ignored until the
 *   user stops scrolling for [TabsContinuousScrollIdleMs] ms. This prevents a long continuous
 *   scroll from cascading through multiple pages.
 * - [PageFlipMode.CONTINUOUS]: convert wheel delta to continuous page offset (smooth, applied
 *   by caller).
 *
 * [selectedIndex], callbacks, and [isAnimating] are read via [rememberUpdatedState] so the
 * pointer-input coroutine is NOT restarted when the page changes mid-scroll.
 */
internal fun Modifier.tabsPageFlipInput(
    pageFlipMode: PageFlipMode,
    vertical: Boolean,
    selectedIndex: Int,
    pageCount: Int,
    onSinglePageChange: (Int) -> Unit,
    onContinuousDelta: ((Float) -> Boolean)? = null,
    isAnimating: () -> Boolean = { false },
): Modifier {
    if (pageCount <= 0) return this
    return composed {
        val latestSelectedIndex = rememberUpdatedState(selectedIndex)
        val latestOnSinglePageChange = rememberUpdatedState(onSinglePageChange)
        val latestOnContinuousDelta = rememberUpdatedState(onContinuousDelta)
        val latestIsAnimating = rememberUpdatedState(isAnimating)
        val scope = rememberCoroutineScope()
        pointerInput(pageFlipMode, vertical, pageCount) {
            var wheelAccum = 0f
            var singleFlipConsumed = false
            var idleResetJob: Job? = null
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    val scroll =
                        event.changes.fold(Offset.Zero) { acc, change ->
                            acc + change.scrollDelta
                        }
                    if (scroll == Offset.Zero) continue
                    val delta = -(if (vertical) scroll.y else scroll.x)
                    val currentSelectedIndex = latestSelectedIndex.value
                    val handled =
                        when (pageFlipMode) {
                            PageFlipMode.SINGLE -> {
                                // Reset idle timer on every wheel event: when the user stops
                                // scrolling for TabsContinuousScrollIdleMs, the session lock
                                // releases and wheelAccum clears, allowing the next flip.
                                idleResetJob?.cancel()
                                idleResetJob = scope.launch {
                                    delay(TabsContinuousScrollIdleMs.milliseconds)
                                    singleFlipConsumed = false
                                    wheelAccum = 0f
                                }

                                if (latestIsAnimating.value() || singleFlipConsumed) {
                                    // Animation in progress OR already flipped this session:
                                    // consume the event so it doesn't reach outer scroll,
                                    // but don't accumulate or flip.
                                    wheelAccum = 0f
                                    true
                                } else {
                                    wheelAccum += delta
                                    var consumed = false
                                    if (abs(wheelAccum) >= WheelSingleThresholdPx) {
                                        val direction = if (wheelAccum > 0f) -1 else 1
                                        val next =
                                            (currentSelectedIndex + direction).coerceIn(0, pageCount - 1)
                                        if (next != currentSelectedIndex) {
                                            latestOnSinglePageChange.value.invoke(next)
                                            consumed = true
                                        }
                                        singleFlipConsumed = true
                                        wheelAccum = 0f
                                    } else {
                                        consumed =
                                            singleModeWheelCanConsume(
                                                selectedIndex = currentSelectedIndex,
                                                pageCount = pageCount,
                                                wheelAccum = wheelAccum,
                                            )
                                    }
                                    consumed
                                }
                            }
                            PageFlipMode.CONTINUOUS -> {
                                val pageSizePx =
                                    (if (vertical) size.height else size.width).coerceAtLeast(1).toFloat()
                                latestOnContinuousDelta.value?.invoke(delta / pageSizePx) ?: false
                            }
                        }
                    if (handled) {
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        }
    }
}
