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

import androidx.compose.ui.platform.OhosLtpoVelocityReporter
import kotlin.math.abs

@ExperimentalTencentComposeUiApi
fun reportTranslateVelocity(pxPerSecond: Float, densityScale: Float? = null) {
    if (!pxPerSecond.isFinite()) {
        return
    }

    val sanitizedVelocity = abs(pxPerSecond)
    if (sanitizedVelocity <= 0f) {
        return
    }

    OhosLtpoVelocityReporter.reportTranslateVelocity(sanitizedVelocity, densityScale)
}

@ExperimentalTencentComposeUiApi
fun reportTranslateProgressVelocity(
    progressPerSecond: Float,
    referenceDistancePx: Float,
    densityScale: Float? = null,
) {
    if (!progressPerSecond.isFinite() || !referenceDistancePx.isFinite()) {
        return
    }

    val physicalVelocity = abs(progressPerSecond) * abs(referenceDistancePx)
    reportTranslateVelocity(pxPerSecond = physicalVelocity, densityScale = densityScale)
}
