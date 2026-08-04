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
import androidx.compose.ui.clearLtpoAnimationFrameRate
import androidx.compose.ui.reportLtpoAnimationFrameRate
import androidx.compose.ui.reportLtpoAnimationNormalizedVelocity
import androidx.compose.ui.reportTranslateVelocity
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTencentComposeUiApi::class)
class OhosLtpoReportingTest {
    @Test
    fun animationAggregatorUsesHighestActiveVoteAndClearsIt() {
        val dispatchedRates = mutableListOf<Int>()
        val aggregator = createAggregator(dispatchedRates)
        val slow = Any()
        val fast = Any()

        aggregator.reportFrameRate(slow, 60, LtpoAnimationRateType.Fallback, false)
        aggregator.reportFrameRate(fast, 90, LtpoAnimationRateType.Physical, false)
        aggregator.clearFrameRate(fast)
        aggregator.clearFrameRate(slow)

        assertEquals(listOf(60, 90, 60, 0), dispatchedRates)
    }

    @Test
    fun infiniteAnimationIsCappedAtSixtyFramesPerSecond() {
        val dispatchedRates = mutableListOf<Int>()
        val aggregator = createAggregator(dispatchedRates)

        aggregator.reportFrameRate(
            token = Any(),
            frameRate = 120,
            rateType = LtpoAnimationRateType.Physical,
            isInfinite = true,
        )

        assertEquals(listOf(60), dispatchedRates)
    }

    @Test
    fun publicReportingApisRouteToCurrentWindow() {
        val translatedVelocities = mutableListOf<Pair<Float, Float>>()
        val animationRates = mutableListOf<Int>()
        val context = createContext("current", translatedVelocities, animationRates)
        val token = Any()

        OhosLtpoSyncReportingScope.withContext(context) {
            reportTranslateVelocity(pxPerSecond = -240f, densityScale = 3f)
            reportLtpoAnimationNormalizedVelocity(token, progressPerSecond = 3f)
            clearLtpoAnimationFrameRate(token)
        }

        assertEquals(listOf(240f to 3f), translatedVelocities)
        assertEquals(listOf(90, 0), animationRates)
    }

    @Test
    fun synchronousWindowWinsOverRegistryFallback() {
        val fallbackRates = mutableListOf<Int>()
        val currentRates = mutableListOf<Int>()
        val fallback = createContext("fallback", mutableListOf(), fallbackRates)
        val current = createContext("current", mutableListOf(), currentRates)

        OhosLtpoReportingRouter.registryFallbackProvider = { fallback }
        try {
            OhosLtpoSyncReportingScope.withContext(current) {
                reportLtpoAnimationFrameRate(
                    token = Any(),
                    frameRate = 72,
                    rateType = LtpoAnimationRateType.Fallback,
                )
            }
        } finally {
            OhosLtpoReportingRouter.registryFallbackProvider = null
        }

        assertEquals(emptyList(), fallbackRates)
        assertEquals(listOf(72), currentRates)
    }

    private fun createAggregator(dispatchedRates: MutableList<Int>) =
        OhosLtpoAnimationAggregator(
            onAnimateFrameRate = dispatchedRates::add,
            densityScale = { 2f },
        )

    private fun createContext(
        id: String,
        translatedVelocities: MutableList<Pair<Float, Float>>,
        animationRates: MutableList<Int>,
    ) = OhosLtpoReportingContext(
        controllerId = id,
        onTranslateVelocity = { velocity, density -> translatedVelocities += velocity to density },
        densityScale = { 2f },
        animationAggregator = createAggregator(animationRates),
    )
}
