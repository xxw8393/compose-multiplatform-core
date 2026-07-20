/*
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

package androidx.compose.ui.platform

import androidx.compose.ui.ExperimentalTencentComposeUiApi
import androidx.compose.ui.LtpoAnimationRateType
import androidx.compose.ui.currentTimeMillis
import androidx.compose.ui.graphics.kLog

/**
 * Per-window animation vote aggregation for LTPO (isolated for multi-instance).
 */
@OptIn(ExperimentalTencentComposeUiApi::class)
internal class OhosLtpoAnimationAggregator(
    private val onAnimateFrameRate: (frameRate: Int) -> Unit,
    private val densityScale: () -> Float,
) {
    private companion object {
        const val DEFAULT_DENSITY_SCALE = 2.76f
        const val MIN_FRAME_RATE = 24
        const val DEFAULT_FRAME_RATE = 60
        const val FRAME_RATE_72 = 72
        const val FRAME_RATE_90 = 90
        const val MAX_FRAME_RATE = 120
        const val INFINITE_FRAME_RATE_CAP = 60
        const val ANIMATION_VOTE_KEEPALIVE_MS = 80L
        const val NO_DISPATCHED_FRAME_RATE = -1
    }

    private val activeVotes = mutableMapOf<Any, AnimationVote>()
    private var lastDispatchedFrameRate = NO_DISPATCHED_FRAME_RATE
    private var lastDispatchTimeMillis = 0L

    fun reportFrameRate(
        token: Any,
        frameRate: Int,
        rateType: LtpoAnimationRateType,
        isInfinite: Boolean,
    ) {
        val sanitizedFrameRate = sanitizeFrameRate(frameRate, isInfinite)
        if (sanitizedFrameRate <= 0) {
            clearFrameRate(token)
            return
        }

        activeVotes[token] = AnimationVote(
            frameRate = sanitizedFrameRate,
            rateType = rateType,
            isInfinite = isInfinite,
        )
        reportAggregatedFrameRate("update")
    }

    fun reportPhysicalVelocity(
        token: Any,
        pxPerSecond: Float,
        explicitDensityScale: Float?,
        isInfinite: Boolean,
    ) {
        if (!pxPerSecond.isFinite() || pxPerSecond <= 0f) {
            clearFrameRate(token)
            return
        }
        val resolvedDensityScale = resolveDensityScale(explicitDensityScale)
        val velocityMmPerSecond = pxPerSecond / (resolvedDensityScale * 160f) * 25.4f
        val frameRate = mapPhysicalVelocityToFrameRate(velocityMmPerSecond)
        if (OhosLtpoDiagnostics.LOG_ENABLED) {
            kLog.i(
                "CMP_LTPO_ANIM physical token=${token.hashCode()} pxPerSecond=$pxPerSecond",
                "velocityMmPerSecond=$velocityMmPerSecond densityScale=$resolvedDensityScale fps=$frameRate"
            )
        }
        reportFrameRate(
            token = token,
            frameRate = frameRate,
            rateType = LtpoAnimationRateType.Physical,
            isInfinite = isInfinite,
        )
    }

    fun reportNormalizedVelocity(
        token: Any,
        progressPerSecond: Float,
        isInfinite: Boolean,
    ) {
        if (!progressPerSecond.isFinite() || progressPerSecond <= 0f) {
            clearFrameRate(token)
            return
        }
        val frameRate = mapNormalizedVelocityToFrameRate(progressPerSecond)
        if (OhosLtpoDiagnostics.LOG_ENABLED) {
            kLog.i(
                "CMP_LTPO_ANIM normalized token=${token.hashCode()} progressPerSecond=$progressPerSecond",
                "fps=$frameRate"
            )
        }
        reportFrameRate(
            token = token,
            frameRate = frameRate,
            rateType = LtpoAnimationRateType.Normalized,
            isInfinite = isInfinite,
        )
    }

    fun clearFrameRate(token: Any) {
        if (activeVotes.remove(token) != null) {
            reportAggregatedFrameRate("clear")
        }
    }

    fun clearAllFrameRates() {
        if (activeVotes.isEmpty()) {
            return
        }
        activeVotes.clear()
        reportAggregatedFrameRate("clearAll")
    }

    private fun reportAggregatedFrameRate(reason: String) {
        val aggregatedFrameRate = activeVotes.values
            .maxWithOrNull(
                compareBy<AnimationVote> { it.frameRate }
                    .thenBy { it.rateType.priority }
            )
            ?.frameRate ?: 0

        dispatchAggregatedFrameRate(aggregatedFrameRate, reason)
    }

    private fun dispatchAggregatedFrameRate(frameRate: Int, reason: String) {
        val nowMillis = currentTimeMillis()
        val elapsedMillis = nowMillis - lastDispatchTimeMillis
        val frameRateChanged = frameRate != lastDispatchedFrameRate
        val keepAliveDue = frameRate > 0 &&
            !frameRateChanged &&
            (elapsedMillis >= ANIMATION_VOTE_KEEPALIVE_MS || elapsedMillis < 0L)

        if (!frameRateChanged && !keepAliveDue) {
            return
        }

        val dispatchReason = if (frameRateChanged) "changed" else "keepAlive"
        if (OhosLtpoDiagnostics.LOG_ENABLED) {
            kLog.i(
                "CMP_LTPO_ANIM aggregate reason=$reason fps=$frameRate",
                "active=${activeVotes.size} dispatch=$dispatchReason elapsedMs=$elapsedMillis"
            )
        }
        onAnimateFrameRate(frameRate)
        lastDispatchedFrameRate = frameRate
        lastDispatchTimeMillis = nowMillis
    }

    private fun sanitizeFrameRate(frameRate: Int, isInfinite: Boolean): Int {
        if (frameRate <= 0) {
            return 0
        }
        val cappedFrameRate = if (isInfinite) {
            minOf(frameRate, INFINITE_FRAME_RATE_CAP)
        } else {
            frameRate
        }
        return cappedFrameRate.coerceIn(MIN_FRAME_RATE, MAX_FRAME_RATE)
    }

    private fun resolveDensityScale(explicitDensityScale: Float?): Float {
        val providedDensityScale = densityScale.invoke()
        val preferredExplicitDensityScale =
            explicitDensityScale?.takeIf {
                it.isFinite() && it > 0f &&
                    !(it <= 1f && providedDensityScale > 1f)
            }
        return when {
            preferredExplicitDensityScale != null -> preferredExplicitDensityScale
            providedDensityScale > 0f -> providedDensityScale
            else -> DEFAULT_DENSITY_SCALE
        }
    }

    private fun mapPhysicalVelocityToFrameRate(velocityMmPerSecond: Float): Int =
        when {
            velocityMmPerSecond > 800f -> FRAME_RATE_90
            velocityMmPerSecond > 77f -> MAX_FRAME_RATE
            velocityMmPerSecond > 46f -> FRAME_RATE_90
            velocityMmPerSecond > 10f -> FRAME_RATE_72
            else -> DEFAULT_FRAME_RATE
        }

    private fun mapNormalizedVelocityToFrameRate(progressPerSecond: Float): Int =
        when {
            progressPerSecond > 2.5f -> FRAME_RATE_90
            progressPerSecond > 0.8f -> FRAME_RATE_72
            else -> DEFAULT_FRAME_RATE
        }

    private val LtpoAnimationRateType.priority: Int
        get() = when (this) {
            LtpoAnimationRateType.Physical -> 3
            LtpoAnimationRateType.Normalized -> 2
            LtpoAnimationRateType.Fallback -> 1
        }

    private data class AnimationVote(
        val frameRate: Int,
        val rateType: LtpoAnimationRateType,
        val isInfinite: Boolean,
    )
}
