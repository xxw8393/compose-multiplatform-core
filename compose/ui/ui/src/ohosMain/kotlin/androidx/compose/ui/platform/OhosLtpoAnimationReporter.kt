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

import androidx.compose.ui.LtpoAnimationRateType
import androidx.compose.ui.ExperimentalTencentComposeUiApi

@OptIn(ExperimentalTencentComposeUiApi::class)
internal object OhosLtpoAnimationReporter {
    fun reportFrameRate(
        token: Any,
        frameRate: Int,
        rateType: LtpoAnimationRateType,
        isInfinite: Boolean,
    ) {
        OhosLtpoReportingRouter.resolveOrNull()?.animationAggregator?.reportFrameRate(
            token = token,
            frameRate = frameRate,
            rateType = rateType,
            isInfinite = isInfinite,
        )
    }

    fun reportPhysicalVelocity(
        token: Any,
        pxPerSecond: Float,
        densityScale: Float?,
        isInfinite: Boolean,
    ) {
        OhosLtpoReportingRouter.resolveOrNull()?.animationAggregator?.reportPhysicalVelocity(
            token = token,
            pxPerSecond = pxPerSecond,
            explicitDensityScale = densityScale,
            isInfinite = isInfinite,
        )
    }

    fun reportNormalizedVelocity(
        token: Any,
        progressPerSecond: Float,
        isInfinite: Boolean,
    ) {
        OhosLtpoReportingRouter.resolveOrNull()?.animationAggregator?.reportNormalizedVelocity(
            token = token,
            progressPerSecond = progressPerSecond,
            isInfinite = isInfinite,
        )
    }

    fun clearFrameRate(token: Any) {
        OhosLtpoReportingRouter.resolveOrNull()?.animationAggregator?.clearFrameRate(token)
    }

    fun clearAllFrameRates() {
        OhosLtpoReportingRouter.resolveOrNull()?.animationAggregator?.clearAllFrameRates()
    }
}
