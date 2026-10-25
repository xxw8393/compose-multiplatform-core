/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.platform

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.skia.DirectContext

/**
 * Covers the L2-cacheability gate added by `fix(ohos/image): balance bitmap pin lifecycle, DMA
 * drain and Canvas null protection`: a decode result may only be cached when it is tied to a live
 * decode session or a real context.
 */
class OhosImageSessionCacheabilityTest {
    @Test
    fun anonymousOwnerRequiresLiveContext() {
        val key = OhosImageDecodeSessionKey(cacheOwnerKey = null, generation = 7)
        assertFalse(isOhosImageDecodeSessionCacheable(key, directContext = null))
    }

    @Test
    fun unknownContextOwnerRequiresLiveContext() {
        val key = OhosImageDecodeSessionKey(cacheOwnerKey = "@ctx1a2b3c@", generation = 0)
        assertFalse(isOhosImageDecodeSessionCacheable(key, directContext = null))
    }

    @Test
    fun controllerOwnerWithoutSessionIsNotCacheable() {
        // No session registered for this controller id: generation/EGL cannot be verified.
        val key = OhosImageDecodeSessionKey(cacheOwnerKey = "Compose_test_absent", generation = 3)
        assertFalse(isOhosImageDecodeSessionCacheable(key, directContext = null))
    }

    @Test
    fun generationIsPartOfTheKey() {
        val a = OhosImageDecodeSessionKey(cacheOwnerKey = "Compose_0", generation = 1)
        val b = OhosImageDecodeSessionKey(cacheOwnerKey = "Compose_0", generation = 2)
        assertTrue(a != b, "generation drift must produce a different session key")
        assertTrue(a.copy(generation = 2) == b)
    }

    @Test
    fun resolvedKeyPrefersGivenControllerId() {
        val withController =
            resolveOhosImageDecodeSessionKey(controllerId = "Compose_1", directContext = null)
        assertTrue(withController.cacheOwnerKey == "Compose_1")

        val anonymous = resolveOhosImageDecodeSessionKey(controllerId = null, directContext = null)
        assertTrue(anonymous.cacheOwnerKey == null)
        assertTrue(anonymous.generation == 0)
    }

    @Test
    fun cacheableTypeIsDirectContextOnly() {
        // Guard against signature drift: the gate takes (key, DirectContext?).
        val fn: (OhosImageDecodeSessionKey, DirectContext?) -> Boolean =
            ::isOhosImageDecodeSessionCacheable
        assertFalse(fn(OhosImageDecodeSessionKey(null, 0), null))
    }
}
