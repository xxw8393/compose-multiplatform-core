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

package androidx.compose.ui.text.font

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Guards the race where Default-dispatcher glyph prewarm finishes [OHOSResolveInterceptor.interceptFontWeight]
 * after Main has already switched [OHOSResolveInterceptor.fontWeightScale] and cleared the cache
 * (e.g. background still holds 400→480 while config expects 400×1.5=600).
 */
class OHOSResolveInterceptorFontWeightCacheTest {

    @AfterTest
    fun resetScale() {
        OHOSResolveInterceptor.fontWeightScale = 1.0f
    }

    @Test
    fun scaleChangeClearsCacheAndNextInterceptUsesNewScale() {
        OHOSResolveInterceptor.fontWeightScale = 1.2f
        assertEquals(480, OHOSResolveInterceptor.interceptFontWeight(FontWeight(400)).weight)

        // Main: switch to 1.5 and clear.
        OHOSResolveInterceptor.fontWeightScale = 1.5f
        assertEquals(
            600,
            OHOSResolveInterceptor.interceptFontWeight(FontWeight(400)).weight,
            "layout after clear must see 400×1.5, not a stale 480",
        )
    }

    @Test
    fun sequentialScaleSwitches_yieldConsistentScaledWeights() {
        OHOSResolveInterceptor.fontWeightScale = 0.8f
        assertEquals(320, OHOSResolveInterceptor.interceptFontWeight(FontWeight(400)).weight)

        OHOSResolveInterceptor.fontWeightScale = 1.0f
        assertEquals(400, OHOSResolveInterceptor.interceptFontWeight(FontWeight(400)).weight)

        OHOSResolveInterceptor.fontWeightScale = 1.5f
        assertEquals(600, OHOSResolveInterceptor.interceptFontWeight(FontWeight(400)).weight)
    }

    @Test
    fun concurrentPrewarmAndScaleFlip_convergesToFinalScale() = runBlocking {
        val gate = Mutex(locked = true)
        val prewarm =
            async(Dispatchers.Default) {
                gate.withLock { }
                repeat(500) {
                    OHOSResolveInterceptor.interceptFontWeight(FontWeight(400))
                }
            }
        val scaler =
            async(Dispatchers.Default) {
                gate.withLock { }
                repeat(500) { i ->
                    OHOSResolveInterceptor.fontWeightScale = if (i % 2 == 0) 1.2f else 1.5f
                }
            }
        gate.unlock()
        awaitAll(prewarm, scaler)

        OHOSResolveInterceptor.fontWeightScale = 1.5f
        assertEquals(600, OHOSResolveInterceptor.interceptFontWeight(FontWeight(400)).weight)
    }
}

