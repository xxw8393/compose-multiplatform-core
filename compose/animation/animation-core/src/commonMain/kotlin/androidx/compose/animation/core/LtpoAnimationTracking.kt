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

package androidx.compose.animation.core

import androidx.compose.ui.ExperimentalTencentComposeUiApi
import androidx.compose.ui.clearLtpoAnimationFrameRate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.reportLtpoAnimationNormalizedVelocity
import androidx.compose.ui.reportLtpoAnimationPhysicalVelocity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.sqrt

@OptIn(ExperimentalTencentComposeUiApi::class)
internal fun <T, V : AnimationVector> reportLtpoAnimationVelocity(
    token: Any,
    typeConverter: TwoWayConverter<T, V>,
    initialValue: T,
    targetValue: T,
    velocityVector: V,
) {
    val velocityMagnitude = vectorMagnitude(velocityVector)
    if (!velocityMagnitude.isFinite() || velocityMagnitude <= 0f) {
        clearLtpoAnimationFrameRate(token)
        return
    }

    when (targetValue) {
        is Offset,
        is Size,
        is IntOffset,
        is IntSize,
        is Rect,
        -> {
            reportLtpoAnimationPhysicalVelocity(
                token = token,
                pxPerSecond = velocityMagnitude,
            )
        }

        else -> {
            val initialVector = typeConverter.convertToVector(initialValue)
            val targetVector = typeConverter.convertToVector(targetValue)
            val totalDistance = vectorDistance(initialVector, targetVector)
            if (!totalDistance.isFinite() || totalDistance <= 0f) {
                clearLtpoAnimationFrameRate(token)
                return
            }
            reportLtpoAnimationNormalizedVelocity(
                token = token,
                progressPerSecond = velocityMagnitude / totalDistance,
            )
        }
    }
}

@OptIn(ExperimentalTencentComposeUiApi::class)
internal fun clearLtpoAnimationVelocity(token: Any) {
    clearLtpoAnimationFrameRate(token)
}

private fun vectorDistance(start: AnimationVector, end: AnimationVector): Float {
    var squaredSum = 0f
    for (index in 0 until start.size) {
        val delta = end[index] - start[index]
        squaredSum += delta * delta
    }
    return sqrt(squaredSum)
}

private fun vectorMagnitude(vector: AnimationVector): Float {
    var squaredSum = 0f
    for (index in 0 until vector.size) {
        val component = vector[index]
        squaredSum += component * component
    }
    return sqrt(squaredSum)
}
