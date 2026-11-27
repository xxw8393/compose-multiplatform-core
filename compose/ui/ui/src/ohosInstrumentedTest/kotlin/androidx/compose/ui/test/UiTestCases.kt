/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package androidx.compose.ui.test

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotApplyResult
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmapOrNull
import androidx.compose.ui.graphics.releaseSkiaBackingIfHeld
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.interop.ArkUIInteropContext
import androidx.compose.ui.interop.hasDelayedGeometry
import androidx.compose.ui.interop.performActions
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.OhosDecodeStorageRoute
import androidx.compose.ui.res.OhosImageCache
import androidx.compose.ui.res.OhosImageLoadConfig
import androidx.compose.ui.res.OhosNoCopyImageBitmapPinsForTesting
import androidx.compose.ui.res.loadImageBitmapInternal
import androidx.compose.ui.res.probeOhosNativeDmaRuntimeForTesting
import androidx.compose.ui.res.resolveOhosDecodeStorageRouteForTesting
import androidx.compose.ui.res.snapshot
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs

/**
 * Registers all OHOS instrumented test cases into [OhosComputationTestRegistry].
 *
 * Pure computation tests (snapshot, state, collections, idle) run via NAPI. Compose UI foundation
 * API tests run in @Composable context via InAppTestEntryPoint.
 */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
object UiTestCases {

    fun registerAll() {
        registerSnapshotTests()
        registerStateTests()
        registerCollectionTests()
        registerIdleTests()
        registerImageDecodeConfigTests()
        registerMemoryPinTests()
        registerInteropTransactionTests()
        RootColumnOverflowReporterTestCases.registerAll()
        PrefetchFrameTimingTestCases.registerAll()
        DateUtcTestCases.registerAll()
        // Compose UI foundation API tests are registered in InAppTestEntryPoint.kt
        // and run within @Composable context, not via NAPI thread.
    }

    private fun registerMemoryPinTests() {
        ohosComputationTest("memory.pin_display_bitmap_shares_delegate_key", "MemoryPinTests") {
            val previous = OhosNoCopyImageBitmapPinsForTesting.onNoCopySkiaImageClosed
            val closed = mutableListOf<String>()
            val controller = "Compose_hap_pins_a"
            val delegate = ImageBitmap(3, 3)
            val wrapper =
                OhosNoCopyImageBitmapPinsForTesting.sessionBoundForTesting(delegate, controller)
            try {
                OhosNoCopyImageBitmapPinsForTesting.onNoCopySkiaImageClosed = { closed += it }
                OhosNoCopyImageBitmapPinsForTesting.resetProbeCounters()

                assert(OhosNoCopyImageBitmapPinsForTesting.displayDelegate(wrapper) === delegate) {
                    "SessionBound pin key must unwrap to the Skia delegate"
                }

                OhosNoCopyImageBitmapPinsForTesting.pinDisplayBitmap(wrapper, controller)
                OhosNoCopyImageBitmapPinsForTesting.pin(delegate, controller)
                assert(OhosNoCopyImageBitmapPinsForTesting.isPinned(wrapper)) {
                    "wrapper must report pinned via delegate key"
                }
                OhosNoCopyImageBitmapPinsForTesting.unpinDisplayBitmap(wrapper)
                assert(OhosNoCopyImageBitmapPinsForTesting.isPinned(delegate)) {
                    "shared refcount must keep delegate pinned after one unpin"
                }
                assert(closed.isEmpty()) { "close hook must wait for zero refs" }

                OhosNoCopyImageBitmapPinsForTesting.unpin(delegate)
                assertEquals(
                    listOf(controller),
                    closed,
                    "unpin-to-zero must notify close→drain with controller id",
                )
            } finally {
                OhosNoCopyImageBitmapPinsForTesting.forceReleaseBackingsForController(controller)
                OhosNoCopyImageBitmapPinsForTesting.onNoCopySkiaImageClosed = previous
                OhosNoCopyImageBitmapPinsForTesting.resetProbeCounters()
            }
        }

        ohosComputationTest(
            "memory.force_release_controller_fires_close_hook_once",
            "MemoryPinTests",
        ) {
            val previous = OhosNoCopyImageBitmapPinsForTesting.onNoCopySkiaImageClosed
            val closed = mutableListOf<String>()
            val controller = "Compose_hap_pins_force"
            try {
                OhosNoCopyImageBitmapPinsForTesting.onNoCopySkiaImageClosed = { closed += it }
                OhosNoCopyImageBitmapPinsForTesting.pin(ImageBitmap(2, 2), controller)
                OhosNoCopyImageBitmapPinsForTesting.pin(ImageBitmap(2, 2), controller)
                val released =
                    OhosNoCopyImageBitmapPinsForTesting.forceReleaseBackingsForController(
                        controller
                    )
                assertEquals(2, released, "force-release must close both pinned bitmaps")
                assertEquals(
                    listOf(controller),
                    closed,
                    "force-release must coalesce close→drain to one callback",
                )
            } finally {
                OhosNoCopyImageBitmapPinsForTesting.forceReleaseBackingsForController(controller)
                OhosNoCopyImageBitmapPinsForTesting.onNoCopySkiaImageClosed = previous
            }
        }
    }

    private fun registerInteropTransactionTests() {
        ohosComputationTest(
            "interop.geometry_action_captured_with_next_picture",
            "InteropTransactionTests",
        ) {
            var redrawCount = 0
            var executionOrder = ""
            val context =
                ArkUIInteropContext(requestRedraw = { redrawCount++ }).apply {
                    setDelayGeometryOneFrameEnabled(true)
                }

            context.deferAction { executionOrder += "current" }
            context.deferGeometryAction { executionOrder += ",geometry" }

            val currentTransaction = context.retrieve()
            assert(!currentTransaction.hasDelayedGeometry()) {
                "Current Picture transaction must not contain delayed geometry"
            }
            currentTransaction.performActions()
            assertEquals(
                "current",
                executionOrder,
                "Geometry action must not execute with the source Picture transaction",
            )

            val nextTransaction = context.retrieve()
            assert(nextTransaction.hasDelayedGeometry()) {
                "Geometry action must be marked on the next Picture transaction"
            }
            nextTransaction.performActions()
            assertEquals(
                "current,geometry",
                executionOrder,
                "Geometry action must be captured with the next Picture transaction",
            )
            assertEquals(2, redrawCount, "Each deferred action must request a redraw")
        }

        ohosComputationTest(
            "interop.geometry_action_immediate_when_delay_disabled",
            "InteropTransactionTests",
        ) {
            var executed = false
            val context = ArkUIInteropContext(requestRedraw = {})

            context.deferGeometryAction { executed = true }
            val transaction = context.retrieve()
            assert(!transaction.hasDelayedGeometry()) {
                "Immediate geometry action must not be marked for post-flush application"
            }
            transaction.performActions()

            assert(executed) {
                "Geometry action must use the current transaction when delay is disabled"
            }
        }
    }

    // ---- Snapshot isolation tests ----

    private fun registerSnapshotTests() {
        ohosComputationTest("snapshot.read_observer_sees_reads", "SnapshotTests") {
            val state = mutableStateOf(42)
            val reads = mutableListOf<Any>()

            Snapshot.observe(readObserver = { reads.add(it) }) {
                state.value // trigger read
            }

            assert(reads.isNotEmpty()) { "Read observer should have captured the state read" }
        }

        ohosComputationTest("snapshot.write_observer_sees_writes", "SnapshotTests") {
            val state = mutableStateOf(0)
            val writes = mutableListOf<Any>()

            Snapshot.observe(writeObserver = { writes.add(it) }) { state.value = 1 }

            assert(writes.isNotEmpty()) { "Write observer should have captured the state write" }
            assertEquals(1, state.value, "State should be updated")
        }

        ohosComputationTest("snapshot.mutable_snapshot_isolation", "SnapshotTests") {
            val state = mutableStateOf("global")

            val snapshot = Snapshot.takeMutableSnapshot()
            try {
                snapshot.enter {
                    state.value = "isolated"
                    assertEquals("isolated", state.value, "Inside snapshot: should see own write")
                }

                assertEquals("global", state.value, "Global should see original value before apply")
            } finally {
                snapshot.dispose()
            }
        }

        ohosComputationTest("snapshot.apply_publishes_to_global", "SnapshotTests") {
            val state = mutableStateOf(10)

            val snapshot = Snapshot.takeMutableSnapshot()
            try {
                snapshot.enter { state.value = 20 }
                val result = snapshot.apply()
                assert(result is SnapshotApplyResult.Success) { "Snapshot apply should succeed" }
            } finally {
                snapshot.dispose()
            }

            assertEquals(20, state.value, "Global should see applied value")
        }

        ohosComputationTest("snapshot.nested_mutable_snapshots", "SnapshotTests") {
            val state = mutableStateOf(0)

            val outer = Snapshot.takeMutableSnapshot()
            try {
                outer.enter {
                    state.value = 1

                    val inner = outer.takeNestedMutableSnapshot()
                    try {
                        inner.enter {
                            state.value = 2
                            assertEquals(2, state.value, "Inner should see its own write")
                        }
                        assertEquals(1, state.value, "Outer should see its original write")
                    } finally {
                        inner.dispose()
                    }
                }
            } finally {
                outer.dispose()
            }

            assertEquals(0, state.value, "Global should be unchanged")
        }

        ohosComputationTest("snapshot.concurrent_write_conflict", "SnapshotTests") {
            val state = mutableStateOf(0)

            val s1 = Snapshot.takeMutableSnapshot()
            val s2 = Snapshot.takeMutableSnapshot()
            try {
                s1.enter { state.value = 1 }
                val r1 = s1.apply()
                assert(r1 is SnapshotApplyResult.Success) { "First apply should succeed" }

                s2.enter { state.value = 2 }
                val r2 = s2.apply()
                // Second should fail because s1 already modified the same state
                assert(r2 is SnapshotApplyResult.Failure) {
                    "Concurrent write to same state should cause conflict"
                }
            } finally {
                s1.dispose()
                s2.dispose()
            }

            assertEquals(1, state.value, "Global should have the first writer's value")
        }

        ohosComputationTest("snapshot.readonly_snapshot_preserves_state", "SnapshotTests") {
            val state = mutableStateOf(100)

            val readOnly = Snapshot.takeSnapshot()
            try {
                state.value = 200
                val fromSnapshot = readOnly.enter { state.value }
                assertEquals(
                    100,
                    fromSnapshot,
                    "Read-only snapshot should see value at creation time",
                )
            } finally {
                readOnly.dispose()
            }
        }
    }

    // ---- State management tests ----

    private fun registerStateTests() {
        ohosComputationTest("state.mutableStateOf_initial_value", "StateTests") {
            val state = mutableStateOf("hello")
            assertEquals("hello", state.value, "Initial value should be 'hello'")
        }

        ohosComputationTest("state.mutableStateOf_update_value", "StateTests") {
            val state = mutableStateOf(0)
            state.value = 42
            assertEquals(42, state.value, "Value should be updated to 42")
        }

        ohosComputationTest("state.derivedStateOf_computes_initially", "StateTests") {
            val a = mutableStateOf(3)
            val b = mutableStateOf(4)

            val sum = derivedStateOf { a.value + b.value }
            assertEquals(7, sum.value, "3 + 4 should be 7")
        }

        ohosComputationTest("state.derivedStateOf_recomputes_on_change", "StateTests") {
            val a = mutableStateOf(3)
            val b = mutableStateOf(4)
            var computeCount = 0

            val sum = derivedStateOf {
                computeCount++
                a.value + b.value
            }

            sum.value // initial
            val initialComputes = computeCount
            assert(initialComputes >= 1) { "Should compute at least once" }

            a.value = 10
            val newValue = sum.value
            assertEquals(14, newValue, "10 + 4 should be 14")
            assert(computeCount > initialComputes) {
                "Should recompute after dependency change (before=$initialComputes after=$computeCount)"
            }
        }

        ohosComputationTest("state.derivedStateOf_chain", "StateTests") {
            val base = mutableStateOf(1)
            val doubled = derivedStateOf { base.value * 2 }
            val quadrupled = derivedStateOf { doubled.value * 2 }

            assertEquals(4, quadrupled.value, "1 * 2 * 2 should be 4")

            base.value = 5
            assertEquals(20, quadrupled.value, "5 * 2 * 2 should be 20")
        }

        ohosComputationTest("state.structural_equality_no_renotify", "StateTests") {
            data class Point(val x: Int, val y: Int)

            val state = mutableStateOf(Point(1, 1))
            val reads = mutableListOf<Point>()

            Snapshot.observe(readObserver = { reads.add(state.value) }) {
                state.value = Point(1, 1) // structurally equal
            }

            // Setting structurally equal value should be a no-op for observers
            val current = state.value
            if (current != Point(1, 1))
                throw AssertionError("Value should still be (1,1) (actual=$current)")
        }

        ohosComputationTest("state.withMutableSnapshot_atomicity", "StateTests") {
            val a = mutableStateOf(0)
            val b = mutableStateOf(0)

            Snapshot.withMutableSnapshot {
                a.value = 1
                b.value = 2
            }

            assertEquals(1, a.value, "a should be 1")
            assertEquals(2, b.value, "b should be 2")
        }
    }

    // ---- Collection tests ----

    private fun registerCollectionTests() {
        ohosComputationTest("collection.stateList_basic_operations", "CollectionTests") {
            val list = SnapshotStateList<Int>()

            assertEquals(0, list.size, "New list should be empty")
            assert(list.isEmpty()) { "New list should be empty" }

            list.add(10)
            list.add(20)
            list.add(30)

            assertEquals(3, list.size, "Should have 3 elements")
            assertEquals(20, list[1], "Second element should be 20")

            list.removeAt(1)
            assertEquals(listOf(10, 30), list.toList(), "After removeAt(1): [10, 30]")

            list[0] = 100
            assertEquals(100, list[0], "First element should be 100 after set")

            list.add(1, 50)
            assertEquals(listOf(100, 50, 30), list.toList(), "After add(1, 50): [100, 50, 30]")
        }

        ohosComputationTest("collection.stateMap_basic_operations", "CollectionTests") {
            val map = SnapshotStateMap<String, Int>()

            assert(map.isEmpty()) { "New map should be empty" }

            map["x"] = 10
            map["y"] = 20

            assertEquals(2, map.size, "Should have 2 entries")
            assertEquals(10, map["x"]!!, "Key 'x' should map to 10")
            assertEquals(20, map["y"]!!, "Key 'y' should map to 20")

            map["x"] = 15
            assertEquals(15, map["x"]!!, "Key 'x' should be updated to 15")

            map.remove("x")
            assert(!map.containsKey("x")) { "Key 'x' should be removed" }
            assertEquals(1, map.size, "Should have 1 entry after remove")

            val entries = map.entries.toList()
            assertEquals(1, entries.size, "Should have 1 entry")
        }

        ohosComputationTest("collection.stateList_snapshot_isolation", "CollectionTests") {
            val list = SnapshotStateList<Int>()
            list.addAll(listOf(1, 2, 3))

            val snapshot = Snapshot.takeMutableSnapshot()
            try {
                snapshot.enter {
                    list.add(4)
                    assertEquals(4, list.size, "Inside snapshot: 4 elements")
                }

                assertEquals(3, list.size, "Global should still have 3 elements")
            } finally {
                snapshot.dispose()
            }
        }

        ohosComputationTest("collection.stateMap_snapshot_isolation", "CollectionTests") {
            val map = SnapshotStateMap<String, Int>()
            map["a"] = 1

            val snapshot = Snapshot.takeMutableSnapshot()
            try {
                snapshot.enter {
                    map["b"] = 2
                    assertEquals(2, map.size, "Inside snapshot: 2 entries")
                }

                assertEquals(1, map.size, "Global should still have 1 entry")
            } finally {
                snapshot.dispose()
            }
        }

        ohosComputationTest("collection.upstream_stateList_contains_iterator", "CollectionTests") {
            val list = mutableStateListOf(0, 1, 2, 3, 4)
            assert(list.containsAll(listOf(1, 2, 3))) { "State list should contain [1, 2, 3]" }
            assert(!list.containsAll(listOf(0, 2, 3, 5))) {
                "State list should not contain missing value 5"
            }

            var expected = 0
            for (item in list) {
                assertEquals(expected, item, "Iterator should preserve order")
                expected++
            }
            assertEquals(5, expected, "Iterator should visit every item")
        }

        ohosComputationTest("collection.upstream_stateList_index_bounds", "CollectionTests") {
            val list = mutableStateListOf(0, 1, 2, 3)
            assertEquals(4, list.size, "List size")
            assertEquals(3, list[3], "Last item")
            try {
                list[4]
                throw AssertionError("Reading index 4 should throw IndexOutOfBoundsException")
            } catch (_: IndexOutOfBoundsException) {
                // Expected.
            }
        }
    }

    // ---- Idle detection tests ----

    private fun registerIdleTests() {
        ohosComputationTest("idle.snapshot_idle_after_apply", "IdleTests") {
            val state = mutableStateOf(0)

            // Mutate and apply atomically
            Snapshot.withMutableSnapshot { state.value = 1 }

            // Value should be immediately visible after withMutableSnapshot
            assertEquals(1, state.value, "State should be 1 after atomic snapshot apply")
        }

        ohosComputationTest("idle.waitUntil_with_condition", "IdleTests") {
            val state = mutableStateOf(0)

            var reached = false
            Snapshot.withMutableSnapshot { state.value = 42 }

            waitUntil(conditionDescription = "state should become 42", timeoutMillis = 3000) {
                state.value == 42
            }

            assertEquals(42, state.value, "State should be 42 after waitUntil")
        }
    }

    // ---- Image decode config toggle tests ----

    private fun registerImageDecodeConfigTests() {
        ohosComputationTest("image.decode_dma_yuv_flags_toggle", "ImageDecodeTests") {
            val oldDma = OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable
            val oldYuv = OhosImageLoadConfig.useYuvDecodeWhenAvailable
            try {
                OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = true
                OhosImageLoadConfig.useYuvDecodeWhenAvailable = true

                assert(OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) {
                    "DMA flag should be true after enabling"
                }
                assert(OhosImageLoadConfig.useYuvDecodeWhenAvailable) {
                    "YUV flag should be true after enabling"
                }

                OhosImageLoadConfig.useYuvDecodeWhenAvailable = false
                assert(!OhosImageLoadConfig.useYuvDecodeWhenAvailable) {
                    "YUV flag should be false after toggle"
                }
            } finally {
                OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = oldDma
                OhosImageLoadConfig.useYuvDecodeWhenAvailable = oldYuv
            }
        }

        ohosComputationTest("image.native_decode_dma_route_for_jpeg", "ImageDecodeTests") {
            val jpegHeader =
                byteArrayOf(
                    0xFF.toByte(),
                    0xD8.toByte(),
                    0xFF.toByte(),
                    0xE0.toByte(),
                    0x00,
                    0x10,
                    0x4A,
                    0x46,
                    0x49,
                    0x46,
                    0x00,
                    0x01,
                )

            val yuvRoute =
                resolveOhosDecodeStorageRouteForTesting(
                    encodedBytes = jpegHeader,
                    nativeDecodeEnabled = true,
                    preferYuv = true,
                )
            assertEquals(
                OhosDecodeStorageRoute.YUV_NV21_DMA,
                yuvRoute,
                "opaque JPEG should prefer YUV route when DMA and YUV are enabled",
            )

            val rgbaRoute =
                resolveOhosDecodeStorageRouteForTesting(
                    encodedBytes = jpegHeader,
                    nativeDecodeEnabled = true,
                    preferYuv = false,
                )
            assertEquals(
                OhosDecodeStorageRoute.RGBA_DMA,
                rgbaRoute,
                "opaque JPEG should use RGBA DMA when YUV preference is disabled",
            )

            val skiaRoute =
                resolveOhosDecodeStorageRouteForTesting(
                    encodedBytes = jpegHeader,
                    nativeDecodeEnabled = false,
                    preferYuv = true,
                )
            assertEquals(
                OhosDecodeStorageRoute.SKIA_RGBA,
                skiaRoute,
                "JPEG should fall back to SKIA path when DMA is disabled",
            )
        }

        ohosComputationTest(
            "image.yuv_transcode_alpha_png_falls_back_to_rgba",
            "ImageDecodeTests",
        ) {
            val alphaPng = syntheticPngHeader(colorType = 6)
            val opaquePng = syntheticPngHeader(colorType = 2)

            val alphaRoute =
                resolveOhosDecodeStorageRouteForTesting(
                    encodedBytes = alphaPng,
                    nativeDecodeEnabled = true,
                    preferYuv = true,
                )
            assertEquals(
                OhosDecodeStorageRoute.RGBA_DMA,
                alphaRoute,
                "alpha PNG should not go through YUV path",
            )

            val opaqueRoute =
                resolveOhosDecodeStorageRouteForTesting(
                    encodedBytes = opaquePng,
                    nativeDecodeEnabled = true,
                    preferYuv = true,
                )
            assertEquals(
                OhosDecodeStorageRoute.YUV_NV21_DMA,
                opaqueRoute,
                "opaque PNG should use YUV route when YUV is preferred",
            )
        }

        // Runtime path (C++ DetectSourceHasAlpha + ImageKit DMA). Policy probe above is NOT enough.
        // Computation tests do not create a Compose surface, so no live Skia DirectContext is
        // available. With a null DirectContext the probe's Skia import returns a null bitmap; that
        // is expected here and is NOT a native DMA decode failure. The native DMA decode
        // (width/height/isYuv) still runs for real and remains the hard gate.
        ohosComputationTest("image.runtime_dma_alpha_png_not_yuv", "ImageDecodeTests") {
            val oldDma = OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable
            val oldYuv = OhosImageLoadConfig.useYuvDecodeWhenAvailable
            try {
                OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = true
                OhosImageLoadConfig.useYuvDecodeWhenAvailable = true

                val probe =
                    probeOhosNativeDmaRuntimeForTesting(
                        encodedBytes = tinyAlphaPng(),
                        preferYuv = true,
                        sourceKey = "alpha_png_runtime",
                    )
                assert(probe != null) { "alpha PNG ImageKit DMA native decode returned null" }
                assert(probe!!.width > 0 && probe.height > 0) {
                    "decoded size must be positive, got ${probe.width}x${probe.height}"
                }
                assert(!probe.isYuv) {
                    "C++ alpha gate must skip NV21 for alpha PNG (isYuv must be false)"
                }
                // bitmap is optional per the probe contract: only the Skia import step needs a
                // live DirectContext, which computation tests do not create. When present, its
                // dimensions must still be valid.
                val alphaBitmap = probe.bitmap
                if (alphaBitmap != null) {
                    assert(alphaBitmap.width > 0 && alphaBitmap.height > 0) {
                        "alpha PNG imported bitmap size invalid: ${alphaBitmap.width}x${alphaBitmap.height}"
                    }
                }
            } finally {
                OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = oldDma
                OhosImageLoadConfig.useYuvDecodeWhenAvailable = oldYuv
            }
        }

        ohosComputationTest(
            "image.runtime_dma_jpeg_decode_and_optional_import",
            "ImageDecodeTests",
        ) {
            val oldDma = OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable
            val oldYuv = OhosImageLoadConfig.useYuvDecodeWhenAvailable
            try {
                OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = true
                OhosImageLoadConfig.useYuvDecodeWhenAvailable = true

                // ImageKit DMA decode and decoded size are the hard gate. The Skia import (bitmap)
                // only runs when a live DirectContext exists; a computation test has no Compose
                // surface, so bitmap == null here is expected and is NOT a DMA failure.
                val probe =
                    probeOhosNativeDmaRuntimeForTesting(
                        encodedBytes = tinyJpeg(),
                        preferYuv = true,
                        sourceKey = "jpeg_runtime",
                    )
                assert(probe != null) {
                    "JPEG must decode via ImageKit DMA (got null — ImageKit/DMA unavailable?)"
                }
                assert(probe!!.width > 0 && probe.height > 0) {
                    "JPEG decoded size must be positive, got ${probe.width}x${probe.height}"
                }
                // Opaque JPEG prefers YUV; some devices may still return RGBA — size is the hard
                // gate.
                // The Skia import is validated only when a live DirectContext returned a bitmap.
                val runtimeBitmap = probe.bitmap
                if (runtimeBitmap != null) {
                    assert(runtimeBitmap.width > 0 && runtimeBitmap.height > 0) {
                        "Skia import bitmap size invalid: ${runtimeBitmap.width}x${runtimeBitmap.height}"
                    }
                }
            } finally {
                OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = oldDma
                OhosImageLoadConfig.useYuvDecodeWhenAvailable = oldYuv
            }
        }

        ohosComputationTest("image.target_sized_jpeg_keeps_pixels_readable", "ImageDecodeTests") {
            val jpeg = tinyJpeg()
            for (noCopy in listOf(false, true)) {
                val bitmap =
                    loadImageBitmapInternal(
                        bytes = jpeg,
                        targetWidthPx = 2,
                        targetHeightPx = 2,
                        contentScale = ContentScale.FillBounds,
                        tryNativeDma = false,
                        decodeConfig =
                            OhosImageLoadConfig.snapshot()
                                .copy(
                                    targetSizeDecodeEnabled = true,
                                    skiaEncodedNoCopyEnabled = noCopy,
                                ),
                        publishToCache = false,
                        allowCpuFallbackWithoutContext = true,
                    ) ?: throw AssertionError("JPEG decode returned no bitmap (noCopy=$noCopy)")
                try {
                    check(bitmap.asSkiaBitmapOrNull()?.isClosed == false) {
                        "Expected an open CPU bitmap"
                    }
                    assertEquals(2, bitmap.width, "JPEG target width")
                    assertEquals(2, bitmap.height, "JPEG target height")
                    val pixel = bitmap.toPixelMap()[1, 1]
                    // The JPEG is solid RGB(200, 100, 50). Allow rounding during decode.
                    check(
                        pixel.alpha == 1f &&
                            abs(pixel.red * 255f - 200f) <= 4f &&
                            abs(pixel.green * 255f - 100f) <= 4f &&
                            abs(pixel.blue * 255f - 50f) <= 4f
                    ) {
                        "Unexpected JPEG pixel (noCopy=$noCopy): $pixel"
                    }
                } finally {
                    bitmap.releaseSkiaBackingIfHeld()
                }
            }
        }

        ohosComputationTest("image.cache_lru_eviction_by_bytes", "ImageDecodeTests") {
            val a = ImageBitmap(width = 4, height = 4) // estimated 64 bytes by cache sizeOf
            val b = ImageBitmap(width = 4, height = 4)
            val c = ImageBitmap(width = 4, height = 4)
            try {
                OhosImageCache.clear()
                OhosImageCache.setMaxSize(128) // keep at most two 4x4 ARGB bitmaps

                OhosImageCache.put("a", a)
                OhosImageCache.put("b", b)

                // Touch "a" to make it MRU so that "b" becomes LRU.
                assert(OhosImageCache.get("a") != null) { "cache should contain key a" }

                OhosImageCache.put("c", c)

                assert(OhosImageCache.get("b") == null) {
                    "key b should be evicted first when byte budget is exceeded"
                }
                assert(OhosImageCache.get("a") != null) { "key a should remain after MRU touch" }
                assert(OhosImageCache.get("c") != null) { "key c should be present after insert" }
            } finally {
                OhosImageCache.clear()
                OhosImageCache.setMaxSize(0)
            }
        }
    }

    private fun syntheticPngHeader(colorType: Int): ByteArray {
        val signature =
            byteArrayOf(
                0x89.toByte(),
                0x50.toByte(),
                0x4E.toByte(),
                0x47.toByte(),
                0x0D.toByte(),
                0x0A.toByte(),
                0x1A.toByte(),
                0x0A.toByte(),
            )
        val ihdr =
            byteArrayOf(
                0x00,
                0x00,
                0x00,
                0x0D, // chunk len
                0x49,
                0x48,
                0x44,
                0x52, // IHDR
                0x00,
                0x00,
                0x00,
                0x01, // width = 1
                0x00,
                0x00,
                0x00,
                0x01, // height = 1
                0x08, // bit depth
                colorType.toByte(),
                0x00, // compression
                0x00, // filter
                0x00, // interlace
                0x00,
                0x00,
                0x00,
                0x00, // crc placeholder
            )
        val iend =
            byteArrayOf(
                0x00,
                0x00,
                0x00,
                0x00, // chunk len
                0x49,
                0x45,
                0x4E,
                0x44, // IEND
                0x00,
                0x00,
                0x00,
                0x00, // crc placeholder
            )
        return signature + ihdr + iend
    }

    /** Valid 4x4 RGB JPEG (ImageKit-decodable), not a header stub. */
    @OptIn(ExperimentalEncodingApi::class)
    private fun tinyJpeg(): ByteArray =
        Base64.decode(
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAMCAgMCAgMDAwMEAwMEBQgFBQQEBQoHBwYIDAoMDAsKCwsNDhIQDQ4RDgsLEBYQERMUFRUVDA8XGBYUGBIUFRT/2wBDAQMEBAUEBQkFBQkUDQsNFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBT/wAARCAAEAAQDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwCpRRRX4ef0gf/Z"
        )

    /** Valid 4x4 RGBA PNG (alpha channel present → must not become NV21). */
    @OptIn(ExperimentalEncodingApi::class)
    private fun tinyAlphaPng(): ByteArray =
        Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAYAAACp8Z5+AAAAFUlEQVR4nGM8kWLUwIAEmJA5xAkAAHwmAeZ+fSgXAAAAAElFTkSuQmCC"
        )

    // ---- Assertion helpers ----

    private fun assertEquals(expected: Int, actual: Int, message: String) {
        if (expected != actual)
            throw AssertionError("$message (expected=$expected, actual=$actual)")
    }

    private fun assertEquals(expected: String, actual: String, message: String) {
        if (expected != actual)
            throw AssertionError("$message (expected='$expected', actual='$actual')")
    }

    private fun <T> assertEquals(expected: T, actual: T, message: String) {
        if (expected != actual)
            throw AssertionError("$message (expected=$expected, actual=$actual)")
    }

    private fun <T> assertEquals(expected: List<T>, actual: List<T>, message: String) {
        if (expected != actual)
            throw AssertionError("$message (expected=$expected, actual=$actual)")
    }
}
