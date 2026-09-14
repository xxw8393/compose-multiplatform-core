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
package androidx.compose.ui.adaptive.breakpoint

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Global singleton breakpoint manager. Works across Android, iOS, and HarmonyOS.
 *
 * Must call [rememberBreakpointManager] in a Composable to bind window size updates.
 * [setBreakpoints] and [setHeightBreakpoints] must be called on the main thread.
 */
object BreakpointManager {
    private val _currentWidthBreakpoint = mutableStateOf(WidthBreakpoint.SM)
    private val _currentHeightBreakpoint = mutableStateOf(HeightBreakpoint.MD)
    val currentWidthBreakpoint: State<WidthBreakpoint> get() = _currentWidthBreakpoint
    val currentHeightBreakpoint: State<HeightBreakpoint> get() = _currentHeightBreakpoint

    private val _widthDp = mutableStateOf(0f)
    private val _heightDp = mutableStateOf(0f)
    val widthDpState: State<Float> get() = _widthDp
    val heightDpState: State<Float> get() = _heightDp

    // Incremented when thresholds change, used as a key to invalidate referenceWidth calculations.
    private val _thresholdVersion = mutableStateOf(0)
    internal val thresholdVersion: State<Int> get() = _thresholdVersion

    // Width thresholds in dp, ordered by ascending value.
    private var widthThresholds: List<Pair<String, Float>> = listOf(
        "xs" to 0f, "sm" to 320f, "md" to 600f, "lg" to 840f, "xl" to 1440f
    )

    // Height thresholds as aspect ratios, ordered by ascending value.
    private var heightThresholds: List<Pair<String, Float>> = listOf(
        "sm" to 0f, "md" to 0.8f, "lg" to 1.2f
    )

    /**
     * Flow of breakpoint changes for non-Composable consumers (e.g. ViewModel).
     *
     * Emits only when the breakpoint actually changes. Emission is asynchronous
     * (coroutine-scheduled), so it is not suitable for same-frame UI reactions.
     *
     * ```kotlin
     * viewModelScope.launch {
     *     BreakpointManager.breakpointFlow.collect { (widthBp, heightBp) -> ... }
     * }
     * ```
     */
    val breakpointFlow: Flow<Pair<WidthBreakpoint, HeightBreakpoint>> =
        snapshotFlow {
            _currentWidthBreakpoint.value to _currentHeightBreakpoint.value
        }.distinctUntilChanged()

    /** Returns the current width breakpoint. */
    fun getCurrentWidthBreakpoint(): WidthBreakpoint = _currentWidthBreakpoint.value

    /** Returns the current height breakpoint. */
    fun getCurrentHeightBreakpoint(): HeightBreakpoint = _currentHeightBreakpoint.value

    /** Returns the current window width in dp. */
    fun getWindowWidthDp(): Float = _widthDp.value

    /** Returns the current window height in dp. */
    fun getWindowHeightDp(): Float = _heightDp.value

    /**
     * Calculates the width breakpoint for an arbitrary width value.
     * @param widthDp Width in dp.
     */
    fun calculateWidthBreakpoint(widthDp: Float): WidthBreakpoint =
        WidthBreakpoint.fromString(calcWidthBp(widthDp))

    /**
     * Calculates the height breakpoint for an arbitrary aspect ratio.
     * @param aspectRatio height / width.
     */
    fun calculateHeightBreakpoint(aspectRatio: Float): HeightBreakpoint =
        HeightBreakpoint.fromString(calcHeightBp(aspectRatio))

    /**
     * Sets custom width breakpoint thresholds in dp. Unspecified parameters retain their current values.
     *
     * Must be called on the main thread.
     *
     * Defaults: xs=0, sm=320, md=600, lg=840, xl=1440
     *
     * Rules:
     * - All values must be >= 0
     * - Must be strictly increasing: xs < sm < md < lg < xl
     *
     * ```kotlin
     * BreakpointManager.setBreakpoints(sm = 400f, md = 700f, lg = 1000f, xl = 1600f)
     * ```
     *
     * @param xs Extra-small threshold (dp), default 0
     * @param sm Small threshold (dp), default 320
     * @param md Medium threshold (dp), default 600
     * @param lg Large threshold (dp), default 840
     * @param xl Extra-large threshold (dp), default 1440
     * @throws IllegalArgumentException if any value is negative or the sequence is not strictly increasing
     */
    fun setBreakpoints(
        xs: Float? = null,
        sm: Float? = null,
        md: Float? = null,
        lg: Float? = null,
        xl: Float? = null
    ) {
        val current = widthThresholds.toMap().toMutableMap()
        xs?.let { current["xs"] = it }
        sm?.let { current["sm"] = it }
        md?.let { current["md"] = it }
        lg?.let { current["lg"] = it }
        xl?.let { current["xl"] = it }

        val orderedKeys = listOf("xs", "sm", "md", "lg", "xl")
        val ordered = orderedKeys.map { key -> key to (current[key] ?: error("Missing threshold: $key")) }

        require(ordered.first().second >= 0f) {
            "Threshold must be >= 0: xs = ${ordered.first().second}"
        }
        for (i in 1 until ordered.size) {
            require(ordered[i].second > ordered[i - 1].second) {
                "Thresholds must be strictly increasing: ${ordered[i - 1].first}(${ordered[i - 1].second}) " +
                    "must be less than ${ordered[i].first}(${ordered[i].second})"
            }
        }

        widthThresholds = ordered
        _thresholdVersion.value++
        val w = _widthDp.value
        val h = _heightDp.value
        if (w > 0 || h > 0) updateBreakpoints(w, h)
    }

    /**
     * Sets custom height breakpoint thresholds as aspect ratios (height/width).
     * Unspecified parameters retain their current values.
     *
     * Must be called on the main thread.
     *
     * Defaults: sm=0, md=0.8, lg=1.2
     *
     * Rules:
     * - All values must be >= 0
     * - Must be strictly increasing: sm < md < lg
     *
     * ```kotlin
     * BreakpointManager.setHeightBreakpoints(md = 0.9f, lg = 1.3f)
     * ```
     *
     * @param sm Landscape threshold (aspect ratio), default 0
     * @param md Square threshold (aspect ratio), default 0.8
     * @param lg Portrait threshold (aspect ratio), default 1.2
     * @throws IllegalArgumentException if any value is negative or the sequence is not strictly increasing
     */
    fun setHeightBreakpoints(
        sm: Float? = null,
        md: Float? = null,
        lg: Float? = null
    ) {
        val current = heightThresholds.toMap().toMutableMap()
        sm?.let { current["sm"] = it }
        md?.let { current["md"] = it }
        lg?.let { current["lg"] = it }

        val orderedKeys = listOf("sm", "md", "lg")
        val ordered = orderedKeys.map { key -> key to (current[key] ?: error("Missing threshold: $key")) }

        require(ordered.first().second >= 0f) {
            "Threshold must be >= 0: sm = ${ordered.first().second}"
        }
        for (i in 1 until ordered.size) {
            require(ordered[i].second > ordered[i - 1].second) {
                "Thresholds must be strictly increasing: ${ordered[i - 1].first}(${ordered[i - 1].second}) " +
                    "must be less than ${ordered[i].first}(${ordered[i].second})"
            }
        }

        heightThresholds = ordered
        _thresholdVersion.value++
        val w = _widthDp.value
        val h = _heightDp.value
        if (w > 0 || h > 0) updateBreakpoints(w, h)
    }

    // Resolves the width breakpoint name for the given dp value.
    private fun calcWidthBp(widthDp: Float): String {
        var result = widthThresholds.firstOrNull()?.first ?: "xs"
        for ((name, threshold) in widthThresholds) {
            if (widthDp >= threshold) result = name else break
        }
        return result
    }

    // Resolves the height breakpoint name for the given aspect ratio.
    private fun calcHeightBp(aspectRatio: Float): String {
        var result = heightThresholds.firstOrNull()?.first ?: "sm"
        for ((name, threshold) in heightThresholds) {
            if (aspectRatio >= threshold) result = name else break
        }
        return result
    }

    internal fun updateBreakpoints(widthDp: Float, heightDp: Float) {
        _widthDp.value = widthDp
        _heightDp.value = heightDp

        val newWidthBp = WidthBreakpoint.fromString(calcWidthBp(widthDp))
        val aspectRatio = if (widthDp > 0f) heightDp / widthDp else 1.0f
        val newHeightBp = HeightBreakpoint.fromString(calcHeightBp(aspectRatio))

        val changed = newWidthBp != _currentWidthBreakpoint.value ||
            newHeightBp != _currentHeightBreakpoint.value
        if (changed) {
            _currentWidthBreakpoint.value = newWidthBp
            _currentHeightBreakpoint.value = newHeightBp
        }
    }
}
