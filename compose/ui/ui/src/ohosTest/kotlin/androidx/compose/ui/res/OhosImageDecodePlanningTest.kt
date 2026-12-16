/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

package androidx.compose.ui.res

import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val PHOTO_WIDTH = 320
private const val PHOTO_HEIGHT = 240
private const val LARGE_TARGET = 480
private const val LARGER_TARGET = 640

class OhosImageDecodePlanningTest {
    @Test
    fun parallelDecodeEnabledDefaultsOnAndCanBeTurnedOff() {
        val original = OhosImageLoadConfig.parallelDecodeEnabled
        try {
            assertTrue(original)
            OhosImageLoadConfig.setParallelDecodeEnabled(false)
            assertFalse(OhosImageLoadConfig.parallelDecodeEnabled)
            OhosImageLoadConfig.setParallelDecodeEnabled(true)
            assertTrue(OhosImageLoadConfig.parallelDecodeEnabled)
        } finally {
            OhosImageLoadConfig.setParallelDecodeEnabled(original)
        }
    }

    @Test
    fun targetSizeOverrideKeepsGlobalSwitchSemantics() {
        val original = OhosImageLoadConfig.enableTargetSizeDecodeExperimental
        try {
            OhosImageLoadConfig.enableTargetSizeDecodeExperimental = false
            assertFalse(resolveTargetSizeDecodeEnabled(200, 120, override = null))
            assertTrue(resolveTargetSizeDecodeEnabled(200, 120, override = true))

            OhosImageLoadConfig.enableTargetSizeDecodeExperimental = true
            assertTrue(resolveTargetSizeDecodeEnabled(200, 120, override = null))
            assertFalse(resolveTargetSizeDecodeEnabled(200, 120, override = false))

            assertFalse(resolveTargetSizeDecodeEnabled(null, 120, override = true))
            assertFalse(resolveTargetSizeDecodeEnabled(200, 0, override = true))
        } finally {
            OhosImageLoadConfig.enableTargetSizeDecodeExperimental = original
        }
    }

    @Test
    fun dmaSwitchDoesNotChangeTargetSizeOverrideSemantics() {
        val originalDma = OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable
        val originalTargetSize = OhosImageLoadConfig.enableTargetSizeDecodeExperimental
        try {
            OhosImageLoadConfig.enableTargetSizeDecodeExperimental = true
            OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = false
            assertTrue(resolveTargetSizeDecodeEnabled(200, 120, override = null))

            OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = true
            assertTrue(resolveTargetSizeDecodeEnabled(200, 120, override = null))
        } finally {
            OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = originalDma
            OhosImageLoadConfig.enableTargetSizeDecodeExperimental = originalTargetSize
        }
    }

    @Test
    fun cropUsesExactTargetSize() {
        val crop = buildDecodePlan(
            srcWidth = 800,
            srcHeight = 600,
            targetWidthPx = 200,
            targetHeightPx = 200,
            contentScale = ContentScale.Crop,
        )

        assertEquals(DecodePlan(200, 200, 2, "target_decode", "ok"), crop)
    }

    @Test
    fun exactTargetOutputsDoNotShareBucketedCacheKeys() {
        // Crop / FillBounds decode to the exact requested size; their cache keys must not be
        // bucketed, otherwise a nearby request would receive a wrongly-sized bitmap.
        val crop321 = buildDecodedBitmapCacheKey(
            sourceKey = "photo",
            targetWidthPx = 321,
            targetHeightPx = 240,
            contentScale = ContentScale.Crop,
            bucketStepPx = 16,
        )
        val crop322 = buildDecodedBitmapCacheKey(
            sourceKey = "photo",
            targetWidthPx = 322,
            targetHeightPx = 240,
            contentScale = ContentScale.Crop,
            bucketStepPx = 16,
        )
        val fillBounds321 = buildDecodedBitmapCacheKey(
            sourceKey = "photo",
            targetWidthPx = 321,
            targetHeightPx = 240,
            contentScale = ContentScale.FillBounds,
            bucketStepPx = 16,
        )
        val fit321 = buildDecodedBitmapCacheKey(
            sourceKey = "photo",
            targetWidthPx = 321,
            targetHeightPx = 240,
            contentScale = ContentScale.Fit,
            bucketStepPx = 16,
        )
        val fit322 = buildDecodedBitmapCacheKey(
            sourceKey = "photo",
            targetWidthPx = 322,
            targetHeightPx = 240,
            contentScale = ContentScale.Fit,
            bucketStepPx = 16,
        )

        assertNotEquals(crop321, crop322)
        assertNotEquals(crop321, fillBounds321)
        assertEquals(fit321, fit322)
    }

    @Test
    fun painterSingleFlightSharesOneOverlappingProducer() = runTest {
        val registry = OhosDecodeFlightRegistry<String, Int>()
        val producerStarted = CompletableDeferred<Unit>()
        val releaseProducer = CompletableDeferred<Unit>()
        var producerCount = 0

        val producer = async {
            registry.decodeOnce("same") {
                producerCount++
                producerStarted.complete(Unit)
                releaseProducer.await()
                42
            }
        }
        producerStarted.await()
        val followers = List(13) {
            async {
                registry.decodeOnce("same") {
                    producerCount++
                    42
                }
            }
        }
        yield()
        releaseProducer.complete(Unit)

        assertEquals(List(14) { 42 }, (listOf(producer) + followers).awaitAll())
        assertEquals(1, producerCount)
    }

    @Test
    fun cancelledProducerLetsFollowerRetry() = runTest {
        val registry = OhosDecodeFlightRegistry<String, Int>()
        val producerStarted = CompletableDeferred<Unit>()
        val neverCompletes = CompletableDeferred<Unit>()
        var followerProducerCount = 0

        val producer = async {
            registry.decodeOnce("same") {
                producerStarted.complete(Unit)
                neverCompletes.await()
                1
            }
        }
        producerStarted.await()
        val follower = async {
            registry.decodeOnce("same") {
                followerProducerCount++
                7
            }
        }
        yield()
        producer.cancel()

        // The cancelled owner must not corrupt the shared decode: the overlapping follower elects
        // a new producer and still resolves a value.
        assertFailsWith<CancellationException> { producer.await() }
        assertEquals(7, follower.await())
        assertEquals(1, followerProducerCount)
    }

    @Test
    fun cancelledFollowerDoesNotStopProducer() = runTest {
        val registry = OhosDecodeFlightRegistry<String, Int>()
        val producerStarted = CompletableDeferred<Unit>()
        val releaseProducer = CompletableDeferred<Unit>()

        val producer = async {
            registry.decodeOnce("same") {
                producerStarted.complete(Unit)
                releaseProducer.await()
                5
            }
        }
        producerStarted.await()
        val follower = async {
            registry.decodeOnce("same") { 9 }
        }
        yield()
        follower.cancel()
        releaseProducer.complete(Unit)

        // A leaving waiter only detaches; the owner keeps decoding and resolves normally.
        assertFailsWith<CancellationException> { follower.await() }
        assertEquals(5, producer.await())
    }

    @Test
    fun failedFlightDoesNotPoisonNextRequest() = runTest {
        val registry = OhosDecodeFlightRegistry<String, Int>()

        assertFailsWith<IllegalStateException> {
            registry.decodeOnce("same") {
                throw IllegalStateException("decode failed")
            }
        }
        // A failed producer must not leave a stuck entry; the next caller produces normally.
        assertEquals(9, registry.decodeOnce("same") { 9 })
    }

    @Test
    fun producerErrorDoesNotHangFollower() = runTest {
        val registry = OhosDecodeFlightRegistry<String, Int>()
        val producerStarted = CompletableDeferred<Unit>()
        val followerRegistered = CompletableDeferred<Unit>()
        val releaseProducer = CompletableDeferred<Unit>()

        val (followerResult, producerResult) = supervisorScope {
            val producer = async {
                registry.decodeOnce("same") {
                    producerStarted.complete(Unit)
                    followerRegistered.await() // Wait until follower is registered as waiter.
                    releaseProducer.await()    // Then release producer to throw.
                    throw OutOfMemoryError("simulated OOM")
                }
            }
            producerStarted.await()
            val follower = async {
                registry.decodeOnce("same") { 99 }
            }
            followerRegistered.complete(Unit)
            yield() // Ensure follower registers as waiter before producer throws.
            releaseProducer.complete(Unit)
            Pair(follower, producer)
        }

        // Producer's Error must propagate to producer caller.
        assertFailsWith<OutOfMemoryError> { producerResult.await() }
        // Follower must not hang — it should get the error, then next call works.
        assertFailsWith<OutOfMemoryError> { followerResult.await() }
        assertEquals(99, registry.decodeOnce("same") { 99 })
    }

    @Test
    fun producerExceptionPropagatedToFollower() = runTest {
        val registry = OhosDecodeFlightRegistry<String, Int>()
        val producerStarted = CompletableDeferred<Unit>()
        val followerRegistered = CompletableDeferred<Unit>()
        val releaseProducer = CompletableDeferred<Unit>()

        val (followerResult, producerResult) = supervisorScope {
            val producer = async {
                registry.decodeOnce("same") {
                    producerStarted.complete(Unit)
                    followerRegistered.await()
                    releaseProducer.await()
                    throw IllegalStateException("decode failed")
                }
            }
            producerStarted.await()
            val follower = async {
                registry.decodeOnce("same") { 42 }
            }
            followerRegistered.complete(Unit)
            yield() // Ensure follower registers before producer throws.
            releaseProducer.complete(Unit)
            Pair(follower, producer)
        }

        assertFailsWith<IllegalStateException> { producerResult.await() }
        assertFailsWith<IllegalStateException> { followerResult.await() }
        assertEquals(42, registry.decodeOnce("same") { 42 })
    }

    @Test
    fun producerFastPathReturnsValueWithoutAwait() = runTest {
        val registry = OhosDecodeFlightRegistry<String, Int>()
        val result = registry.decodeOnce("unique") { 77 }
        assertEquals(77, result)
    }

    @Test
    fun differentFlightKeysDecodeIndependently() = runTest {
        val registry = OhosDecodeFlightRegistry<String, Int>()
        var producerCount = 0

        val first = async { registry.decodeOnce("a") { producerCount++; 1 } }
        val second = async { registry.decodeOnce("b") { producerCount++; 2 } }

        assertEquals(listOf(1, 2), awaitAll(first, second))
        assertEquals(2, producerCount)
    }

    @Test
    fun sessionAwareCacheKeySeparatesOwnerAndGeneration() {
        val base = buildSessionAwareDecodedBitmapCacheKey(
            sourceKey = "path_rawfile/photo.jpg",
            cacheOwnerKey = "controller",
            targetWidthPx = 320,
            targetHeightPx = 240,
            contentScale = ContentScale.Crop,
        )
        val otherOwner = buildSessionAwareDecodedBitmapCacheKey(
            sourceKey = "path_rawfile/photo.jpg",
            cacheOwnerKey = "other-controller",
            targetWidthPx = 320,
            targetHeightPx = 240,
            contentScale = ContentScale.Crop,
        )
        val nextGeneration = buildSessionAwareDecodedBitmapCacheKey(
            sourceKey = "path_rawfile/photo.jpg",
            cacheOwnerKey = "controller",
            targetWidthPx = 320,
            targetHeightPx = 240,
            contentScale = ContentScale.Crop,
            directContextGeneration = 1,
        )

        assertNotEquals(base, otherOwner)
        assertNotEquals(base, nextGeneration)
    }

    @Test
    fun sessionAwareLeaveKeyMatchesDecodePut_whenAutoLayoutSizesAndLegacyTargetFlagOff() {
        // Auto-layout supplies decode sizes; caller override stays null; legacy global flag off →
        // decode puts @targetDecodefalse. Leave must use the same bit (not a synthetic true).
        val original = OhosImageLoadConfig.enableTargetSizeDecodeExperimental
        try {
            OhosImageLoadConfig.enableTargetSizeDecodeExperimental = false
            val decodeWidth = 200
            val decodeHeight = 120
            val callerOverride: Boolean? = null
            val putEnabled = resolveTargetSizeDecodeEnabled(decodeWidth, decodeHeight, callerOverride)
            assertFalse(putEnabled, "legacy flag off → full-intrinsic decode bit")

            val putKey = buildSessionAwareDecodedBitmapCacheKey(
                sourceKey = "path_rawfile/photo.jpg",
                cacheOwnerKey = "controller",
                targetWidthPx = decodeWidth,
                targetHeightPx = decodeHeight,
                contentScale = null,
                targetSizeDecodeEnabled = putEnabled,
                directContextGeneration = 0,
            )
            // Pre-fix mistake: synthesize override=true for leave because auto-layout had sizes.
            val leaveBugKey = buildSessionAwareDecodedBitmapCacheKey(
                sourceKey = "path_rawfile/photo.jpg",
                cacheOwnerKey = "controller",
                targetWidthPx = decodeWidth,
                targetHeightPx = decodeHeight,
                contentScale = null,
                targetSizeDecodeEnabled = resolveTargetSizeDecodeEnabled(
                    decodeWidth,
                    decodeHeight,
                    override = true,
                ),
                directContextGeneration = 0,
            )
            assertNotEquals(
                putKey,
                leaveBugKey,
                "synthetic leave @targetDecodetrue must not match put @targetDecodefalse",
            )

            val leaveFixedKey = buildSessionAwareDecodedBitmapCacheKey(
                sourceKey = "path_rawfile/photo.jpg",
                cacheOwnerKey = "controller",
                targetWidthPx = decodeWidth,
                targetHeightPx = decodeHeight,
                contentScale = null,
                targetSizeDecodeEnabled = resolveTargetSizeDecodeEnabled(
                    decodeWidth,
                    decodeHeight,
                    callerOverride,
                ),
                directContextGeneration = 0,
            )
            assertEquals(putKey, leaveFixedKey)
            assertTrue(putKey.contains("@targetDecodefalse"))
        } finally {
            OhosImageLoadConfig.enableTargetSizeDecodeExperimental = original
        }
    }

    @Test
    fun composeResourceSharesFullSizeCacheKeyOnlyWhenBothDimensionsReachSourceSize() {
        fun key(
            width: Int,
            height: Int,
        ): String {
            val (decodeWidth, decodeHeight) =
                resolveComposeResourceDecodeSize(PHOTO_WIDTH, PHOTO_HEIGHT, width, height)
            return buildSessionAwareDecodedBitmapCacheKey(
                sourceKey = "compose_resource_photo.jpg",
                cacheOwnerKey = "controller",
                targetWidthPx = decodeWidth,
                targetHeightPx = decodeHeight,
                contentScale = null,
                targetSizeDecodeEnabled = true,
                bucketStepPx = 16,
            )
        }

        val original = key(PHOTO_WIDTH, PHOTO_HEIGHT)
        assertEquals(original, key(LARGE_TARGET, LARGE_TARGET))
        assertEquals(original, key(LARGER_TARGET, LARGER_TARGET))
        assertEquals(original, key(PHOTO_WIDTH, LARGE_TARGET))
        assertEquals(original, key(LARGE_TARGET, PHOTO_HEIGHT))
        assertNotEquals(original, key(PHOTO_WIDTH - 1, LARGE_TARGET))
        assertNotEquals(original, key(LARGE_TARGET, PHOTO_HEIGHT - 1))
    }

    @Test
    fun composeResourceKeepsUnspecifiedDecodeDimensions() {
        assertEquals(
            null to null,
            resolveComposeResourceDecodeSize(PHOTO_WIDTH, PHOTO_HEIGHT, null, null),
        )
        assertEquals(
            LARGE_TARGET to null,
            resolveComposeResourceDecodeSize(PHOTO_WIDTH, PHOTO_HEIGHT, LARGE_TARGET, null),
        )
        assertEquals(
            null to LARGE_TARGET,
            resolveComposeResourceDecodeSize(PHOTO_WIDTH, PHOTO_HEIGHT, null, LARGE_TARGET),
        )
    }

    @Test
    fun painterFlightKeySeparatesOutputAffectingInputs() {
        val base = OhosPainterDecodeFlightKey(
            sourceKey = "path_rawfile/photo.jpg",
            cacheOwnerKey = "controller",
            targetWidthPx = 320,
            targetHeightPx = 240,
            contentScaleKey = "crop",
            targetSizeDecodeEnabled = true,
            directContextGeneration = 4,
            hasDirectContext = false,
        )
        val variants = listOf(
            base.copy(sourceKey = "path_rawfile/other.jpg"),
            base.copy(cacheOwnerKey = "other-controller"),
            base.copy(targetWidthPx = 640),
            base.copy(targetHeightPx = 480),
            base.copy(contentScaleKey = "fit"),
            base.copy(targetSizeDecodeEnabled = false),
            base.copy(directContextGeneration = 5),
            base.copy(hasDirectContext = true),
        )

        // Any output-affecting input change must produce a distinct overlap identity so callers
        // never share a decode that would produce the wrong bitmap.
        assertTrue(variants.all { it != base })
    }

    @Test
    fun imageCacheSessionPolicyDependsOnBitmapLifetimeNotRendererIdentity() {
        assertTrue(
            requiresActiveGraphicsSessionForCache(
                OhosImageCacheSessionPolicy.RequireActiveGraphicsSession,
                isSessionBoundBitmap = false,
            ),
        )
        assertFalse(
            requiresActiveGraphicsSessionForCache(
                OhosImageCacheSessionPolicy.SessionIndependent,
                isSessionBoundBitmap = true,
            ),
        )
        assertFalse(
            requiresActiveGraphicsSessionForCache(
                OhosImageCacheSessionPolicy.InferFromBitmap,
                isSessionBoundBitmap = false,
            ),
        )
        assertTrue(
            requiresActiveGraphicsSessionForCache(
                OhosImageCacheSessionPolicy.InferFromBitmap,
                isSessionBoundBitmap = true,
            ),
        )
    }

    @Test
    fun explicitTargetCanStillWaitForVisibility() {
        val visibility = OhosImageDecodeTarget(requireVisibleForDecode = true)

        assertFalse(
            shouldStartOhosResourceDecode(
                useAutoLayoutTarget = false,
                targetReady = false,
                visibilityTarget = visibility,
            ),
        )
        visibility.visibleForDecode = true
        assertTrue(
            shouldStartOhosResourceDecode(
                useAutoLayoutTarget = false,
                targetReady = false,
                visibilityTarget = visibility,
            ),
        )
    }

    @Test
    fun autoTargetStillWaitsForSizeAfterBecomingVisible() {
        val visibility = OhosImageDecodeTarget(requireVisibleForDecode = true)
        visibility.visibleForDecode = true

        assertFalse(
            shouldStartOhosResourceDecode(
                useAutoLayoutTarget = true,
                targetReady = false,
                visibilityTarget = visibility,
            ),
        )
        assertTrue(
            shouldStartOhosResourceDecode(
                useAutoLayoutTarget = true,
                targetReady = true,
                visibilityTarget = visibility,
            ),
        )
    }
}
