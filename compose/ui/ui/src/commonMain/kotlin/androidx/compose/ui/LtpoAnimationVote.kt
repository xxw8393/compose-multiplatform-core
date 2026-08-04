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

package androidx.compose.ui

import androidx.compose.ui.platform.OhosLtpoAnimationReporter

@ExperimentalTencentComposeUiApi
enum class LtpoAnimationRateType {
    Physical,
    Normalized,
    Fallback,
}

@ExperimentalTencentComposeUiApi
fun reportLtpoAnimationFrameRate(
    token: Any,
    frameRate: Int,
    rateType: LtpoAnimationRateType,
    isInfinite: Boolean = false,
) {
    OhosLtpoAnimationReporter.reportFrameRate(
        token = token,
        frameRate = frameRate,
        rateType = rateType,
        isInfinite = isInfinite,
    )
}

@ExperimentalTencentComposeUiApi
fun reportLtpoAnimationPhysicalVelocity(
    token: Any,
    pxPerSecond: Float,
    densityScale: Float? = null,
    isInfinite: Boolean = false,
) {
    OhosLtpoAnimationReporter.reportPhysicalVelocity(
        token = token,
        pxPerSecond = kotlin.math.abs(pxPerSecond),
        densityScale = densityScale,
        isInfinite = isInfinite,
    )
}

@ExperimentalTencentComposeUiApi
fun reportLtpoAnimationNormalizedVelocity(
    token: Any,
    progressPerSecond: Float,
    isInfinite: Boolean = false,
) {
    OhosLtpoAnimationReporter.reportNormalizedVelocity(
        token = token,
        progressPerSecond = kotlin.math.abs(progressPerSecond),
        isInfinite = isInfinite,
    )
}

@ExperimentalTencentComposeUiApi
fun clearLtpoAnimationFrameRate(token: Any) {
    OhosLtpoAnimationReporter.clearFrameRate(token)
}

@ExperimentalTencentComposeUiApi
fun clearAllLtpoAnimationFrameRates() {
    OhosLtpoAnimationReporter.clearAllFrameRates()
}
